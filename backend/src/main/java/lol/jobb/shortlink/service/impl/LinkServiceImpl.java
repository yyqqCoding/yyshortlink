package lol.jobb.shortlink.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lol.jobb.shortlink.auth.Actor;
import lol.jobb.shortlink.common.IdGenerator;
import lol.jobb.shortlink.common.Problem;
import lol.jobb.shortlink.domain.ShortLink;
import lol.jobb.shortlink.domain.dto.LinkCreateDTO;
import lol.jobb.shortlink.domain.vo.LinkVO;
import lol.jobb.shortlink.mapper.ShortLinkMapper;
import lol.jobb.shortlink.mapper.AccountMapper;
import lol.jobb.shortlink.redirect.RedirectCache;
import lol.jobb.shortlink.service.IGroupService;
import lol.jobb.shortlink.service.IKeyService;
import lol.jobb.shortlink.service.ILinkService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 短链管理业务实现。 */
@Service
public class LinkServiceImpl implements ILinkService {
    private final ShortLinkMapper mapper;
    private final AccountMapper accounts;
    private final IGroupService groups;
    private final RedirectCache cache;
    private final IKeyService limits;
    private final String host;
    private final String domain;

    public LinkServiceImpl(ShortLinkMapper mapper, AccountMapper accounts, IGroupService groups, RedirectCache cache,
            IKeyService limits, @Value("${shortlink.domain}") String domain) {
        this.mapper = mapper;
        this.accounts = accounts;
        this.groups = groups;
        this.cache = cache;
        this.limits = limits;
        this.domain = domain;
        this.host = URI.create(domain).getHost();
    }

    private ShortLink owned(long id) {
        ShortLink link = mapper.selectById(id);
        if (link == null || link.getUserId() != Actor.current().userId()) {
            throw Problem.missing();
        }
        return link;
    }

    @Override
    public LinkVO detail(long id) {
        return view(owned(id));
    }

    private LinkVO view(ShortLink link) {
        return LinkVO.from(link, domain);
    }

    @Transactional
    @Override
    public LinkVO create(LinkCreateDTO request) {
        return batch(List.of(request)).get(0);
    }

    @Transactional
    @Override
    public List<LinkVO> batch(List<LinkCreateDTO> requests) {
        var actor = Actor.current();
        actor.write();
        Problem.require(requests != null && !requests.isEmpty() && requests.size() <= 100, "每次创建1至100条链接");
        limits.limit("create:" + actor.userId(), 100, requests.size());
        accounts.lock(actor.userId());
        var result = new ArrayList<LinkVO>();
        var codes = new ArrayList<String>();
        for (LinkCreateDTO request : requests) {
            ShortLink link = buildLink(actor.userId(), request);
            insertWithUniqueCode(link);
            codes.add(link.getShortCode());
            result.add(view(link));
        }
        indexAfterCommit(codes);
        return result;
    }

    private ShortLink buildLink(long userId, LinkCreateDTO request) {
        long group = request.groupId() == null ? groups.defaultId(userId) : request.groupId();
        groups.owned(userId, group);
        validate(request.targetUrl(), request.name(), request.remark());
        var link = new ShortLink();
        link.setUserId(userId);
        link.setGroupId(group);
        link.setName(request.name().strip());
        link.setTargetUrl(request.targetUrl());
        link.setRemark(request.remark());
        link.setExpireAt(expiration(request.expireAt()));
        link.setStatus(1);
        link.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        link.setUpdatedAt(link.getCreatedAt());
        return link;
    }

    private void insertWithUniqueCode(ShortLink link) {
        for (int attempt = 0; attempt < 8; attempt++) {
            link.setShortCode(IdGenerator.shortCode());
            if (mapper.exists(new LambdaQueryWrapper<ShortLink>()
                    .eq(ShortLink::getShortCode, link.getShortCode()))) {
                continue;
            }
            try {
                mapper.insert(link);
                return;
            } catch (org.springframework.dao.DuplicateKeyException duplicate) {
                // 并发创建可能抢先写入同一短码，重新分配后再试。
            }
        }
        throw new Problem(503, "短码分配繁忙，请重试");
    }

    /** 事务回滚时不向布隆过滤器写入未生效的短码。 */
    private void indexAfterCommit(List<String> codes) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    for (String code : codes) {
                        try {
                            cache.add(code);
                        } catch (Exception failure) {
                            org.slf4j.LoggerFactory.getLogger(LinkServiceImpl.class)
                                    .error("Bloom index update failed after link commit", failure);
                        }
                    }
                }
            });
        }
    }

    @Override
    public Map<String, Object> list(Long group, String search, String status, int page, int size) {
        Problem.require(page >= 1 && size >= 1 && size <= 100, "分页参数无效");
        Problem.require(status == null || status.isBlank()
                || Set.of("ACTIVE", "DISABLED", "EXPIRED", "DELETED").contains(status), "状态无效");
        long user = Actor.current().userId();
        if (group != null) {
            groups.owned(user, group);
        }
        var query = new LambdaQueryWrapper<ShortLink>().eq(ShortLink::getUserId, user).eq(group != null,
                ShortLink::getGroupId, group);
        if ("DELETED".equals(status)) {
            query.eq(ShortLink::getStatus, 2);
        } else {
            query.ne(ShortLink::getStatus, 2);
        }
        if ("DISABLED".equals(status)) {
            query.eq(ShortLink::getStatus, 0);
        }
        if ("ACTIVE".equals(status)) {
            query.eq(ShortLink::getStatus, 1).and(w -> w.isNull(ShortLink::getExpireAt).or()
                    .gt(ShortLink::getExpireAt, LocalDateTime.now(ZoneOffset.UTC)));
        }
        if ("EXPIRED".equals(status)) {
            query.eq(ShortLink::getStatus, 1).le(ShortLink::getExpireAt, LocalDateTime.now(ZoneOffset.UTC));
        }
        if (search != null && !search.isBlank()) {
            Problem.require(search.length() <= 100, "搜索内容过长");
            query.and(w -> w.like(ShortLink::getName, search).or().like(ShortLink::getTargetUrl, search).or()
                    .eq(ShortLink::getShortCode, search));
        }
        long total = mapper.selectCount(query);
        query.orderByDesc(ShortLink::getId).last("limit " + size + " offset " + ((long) (page - 1) * size));
        return Map.of("records", mapper.selectList(query).stream().map(this::view).toList(), "total", total,
                "page", page, "pageSize", size);
    }

    @Transactional
    @Override
    public LinkVO update(long id, Map<String, Object> request) {
        var actor = Actor.current();
        actor.write();
        accounts.lock(actor.userId());
        ShortLink link = owned(id);
        editable(link);
        String url = request.containsKey("targetUrl")
                ? Objects.toString(request.get("targetUrl"), null)
                : link.getTargetUrl();
        String name = request.containsKey("name") ? Objects.toString(request.get("name"), null) : link.getName();
        String remark = request.containsKey("remark")
                ? Objects.toString(request.get("remark"), null)
                : link.getRemark();
        validate(url, name, remark);
        link.setTargetUrl(url);
        link.setName(name.strip());
        link.setRemark(remark);
        if (request.containsKey("groupId")) {
            long groupId = Long.parseLong(request.get("groupId").toString());
            groups.owned(actor.userId(), groupId);
            link.setGroupId(groupId);
        }
        if (request.containsKey("expireAt")) {
            link.setExpireAt(expiration(Objects.toString(request.get("expireAt"), null)));
        }
        link.setUpdatedAt(LocalDateTime.now(ZoneOffset.UTC));
        mapper.updateById(link);
        cache.invalidateAfterCommit(link.getShortCode());
        return view(link);
    }

    @Transactional
    @Override
    public Map<String, Integer> change(List<Long> ids, String operation, Long group, Integer status) {
        var actor = Actor.current();
        actor.write();
        accounts.lock(actor.userId());
        Problem.require(
                ids != null && !ids.isEmpty() && ids.size() <= 100 && new HashSet<>(ids).size() == ids.size(),
                "请选择1至100条不同链接");
        if (operation.equals("move")) {
            Problem.require(group != null, "请选择目标分组");
            groups.owned(actor.userId(), group);
        }
        if (operation.equals("status")) {
            Problem.require(status != null && (status == 0 || status == 1), "状态无效");
        }
        Problem.require(ids.stream().noneMatch(Objects::isNull), "链接编号不能为空");
        var links = mapper.selectList(new LambdaQueryWrapper<ShortLink>()
                .eq(ShortLink::getUserId, actor.userId())
                .in(ShortLink::getId, ids)
                .orderByAsc(ShortLink::getId));
        if (links.size() != ids.size()) {
            throw Problem.missing();
        }
        links.forEach(this::editable);
        var update = Wrappers.<ShortLink>lambdaUpdate()
                .eq(ShortLink::getUserId, actor.userId())
                .in(ShortLink::getId, ids)
                .set(ShortLink::getUpdatedAt, LocalDateTime.now(ZoneOffset.UTC));
        switch (operation) {
            case "move" -> update.set(ShortLink::getGroupId, group);
            case "status" -> update.set(ShortLink::getStatus, status);
            case "delete" -> update.set(ShortLink::getStatus, 2)
                    .set(ShortLink::getDeletedAt, LocalDateTime.now(ZoneOffset.UTC));
            default -> throw new Problem(400, "不支持的批量操作");
        }
        mapper.update(null, update);
        links.forEach(link -> cache.invalidateAfterCommit(link.getShortCode()));
        return Map.of("updatedCount", links.size());
    }

    private void editable(ShortLink link) {
        if (link.getStatus() == 2) {
            throw new Problem(409, "已删除链接不能修改");
        }
    }

    private LocalDateTime expiration(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        var t = LocalDateTime.ofInstant(OffsetDateTime.parse(value).toInstant(), ZoneOffset.UTC);
        Problem.require(t.isAfter(LocalDateTime.now(ZoneOffset.UTC)), "过期时间必须晚于当前时间");
        return t;
    }

    private void validate(String url, String name, String remark) {
        Problem.require(url != null && url.length() <= 4096 && !url.chars().anyMatch(Character::isISOControl),
                "目标网址不合法");
        try {
            var uri = new URI(url);
            Problem.require(
                    Set.of("http", "https").contains(uri.getScheme() == null ? "" : uri.getScheme().toLowerCase())
                            && uri.getHost() != null && uri.getRawUserInfo() == null
                            && !uri.getHost().equalsIgnoreCase(host)
                            && !uri.getHost().equalsIgnoreCase("www." + host),
                    "请输入平台之外的HTTP(S)网址");
        } catch (URISyntaxException e) {
            throw new Problem(400, "目标网址不合法");
        }
        Problem.require(name != null && !name.isBlank() && name.strip().length() <= 100, "链接名称需为1至100字符");
        Problem.require(remark == null || remark.length() <= 500, "备注最多500字符");
    }
}
