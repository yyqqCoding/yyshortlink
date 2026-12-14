package lol.jobb.shortlink.domain.dto;

public record LinkCreateDTO(String targetUrl, String name, String remark, Long groupId, String expireAt) {
}
