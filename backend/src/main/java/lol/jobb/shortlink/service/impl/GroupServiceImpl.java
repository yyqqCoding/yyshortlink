package lol.jobb.shortlink.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lol.jobb.shortlink.auth.Actor;
import lol.jobb.shortlink.common.Problem;
import lol.jobb.shortlink.domain.Group;
import lol.jobb.shortlink.domain.ShortLink;
import lol.jobb.shortlink.domain.vo.GroupVO;
import lol.jobb.shortlink.mapper.GroupMapper;
import lol.jobb.shortlink.mapper.ShortLinkMapper;
import lol.jobb.shortlink.mapper.AccountMapper;
import lol.jobb.shortlink.service.IGroupService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** 短链分组业务实现。 */
@Service
@RequiredArgsConstructor
public class GroupServiceImpl implements IGroupService {
    private final AccountMapper accounts;
    private final GroupMapper groupMapper;
    private final ShortLinkMapper linkMapper;

    @Override
    public void createDefault(long user) {
        insertGroup(user, "默认分组", true);
    }

    private long insertGroup(long user, String name, boolean isDefault) {
        Group group = new Group();
        group.setUserId(user);
        group.setName(name);
        group.setIsDefault(isDefault ? 1 : 0);
        group.setSortOrder(isDefault ? 0 : groupMapper.nextOrder(user));
        groupMapper.insert(group);
        return group.getId();
    }

    @Override
    public long defaultId(long user) {
        Long id = groupMapper.findDefaultId(user);
        if (id == null) {
            throw Problem.missing();
        }
        return id;
    }

    @Override
    public void owned(long user, long group) {
        if (!groupMapper
                .exists(Wrappers.<Group>lambdaQuery().eq(Group::getUserId, user).eq(Group::getId, group))) {
            throw Problem.missing();
        }
    }

    @Transactional(readOnly = true)
    @Override
    public List<GroupVO> list() {
        return groupMapper.listWithCounts(Actor.current().userId());
    }

    @Transactional
    @Override
    public GroupVO create(String name) {
        long user = lockWriter();
        String validName = validateName(name);
        if (groupMapper.selectCount(Wrappers.<Group>lambdaQuery().eq(Group::getUserId, user)) >= 100) {
            throw new Problem(409, "分组上限为100个");
        }
        return groupMapper.detail(insertGroup(user, validName, false), user);
    }

    @Transactional
    @Override
    public GroupVO rename(long id, String name) {
        long user = lockWriter();
        owned(user, id);
        groupMapper.update(null,
                Wrappers.<Group>lambdaUpdate().eq(Group::getId, id).set(Group::getName, validateName(name)));
        return groupMapper.detail(id, user);
    }

    @Transactional
    @Override
    public Map<String, Object> delete(long id) {
        long user = lockWriter();
        owned(user, id);
        long target = defaultId(user);
        if (id == target) {
            throw new Problem(409, "默认分组不能删除");
        }
        int moved = linkMapper.update(null, Wrappers.<ShortLink>lambdaUpdate()
                .eq(ShortLink::getUserId, user)
                .eq(ShortLink::getGroupId, id)
                .set(ShortLink::getGroupId, target));
        groupMapper.deleteById(id);
        return Map.of("deletedGroupId", Long.toString(id), "defaultGroupId", Long.toString(target),
                "movedLinkCount", moved);
    }

    @Transactional
    @Override
    public void reorder(List<Long> ids) {
        long user = lockWriter();
        var current = groupMapper.findSortableIds(user);
        if (ids == null || ids.size() != current.size() || !new HashSet<>(ids).equals(new HashSet<>(current))) {
            throw new Problem(409, "分组列表已变化，请刷新");
        }
        for (int i = 0; i < ids.size(); i++) {
            groupMapper.update(null,
                    Wrappers.<Group>lambdaUpdate().eq(Group::getId, ids.get(i)).set(Group::getSortOrder, i + 1));
        }
    }

    private long lockWriter() {
        Actor actor = Actor.current();
        actor.write();
        accounts.lock(actor.userId());
        return actor.userId();
    }

    private String validateName(String s) {
        Problem.require(s != null, "请输入分组名称");
        s = s.strip();
        Problem.require(!s.isEmpty() && s.length() <= 50 && s.chars().noneMatch(Character::isISOControl),
                "分组名称需为1至50个有效字符");
        return s;
    }
}
