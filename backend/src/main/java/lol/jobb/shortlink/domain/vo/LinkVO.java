package lol.jobb.shortlink.domain.vo;

import lol.jobb.shortlink.domain.ShortLink;

import java.time.ZoneOffset;

/** 对外使用字符串 ID，避免浏览器丢失长整型精度。 */
public record LinkVO(
        String id,
        String groupId,
        String shortCode,
        String shortUrl,
        String targetUrl,
        String name,
        String remark,
        String status,
        String expireAt,
        String createdAt) {

    public static LinkVO from(ShortLink link, String domain) {
        String expiration = link.getExpireAt() == null
                ? null : link.getExpireAt().toInstant(ZoneOffset.UTC).toString();
        return new LinkVO(
                link.getId().toString(),
                link.getGroupId().toString(),
                link.getShortCode(),
                domain + "/" + link.getShortCode(),
                link.getTargetUrl(),
                link.getName(),
                link.getRemark(),
                link.getEffectiveStatus(),
                expiration,
                link.getCreatedAt().toInstant(ZoneOffset.UTC).toString());
    }
}
