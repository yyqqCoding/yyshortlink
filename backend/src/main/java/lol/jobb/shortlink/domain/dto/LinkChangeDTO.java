package lol.jobb.shortlink.domain.dto;

import java.util.List;

public record LinkChangeDTO(List<Long> linkIds, Long groupId, Integer status) {
}
