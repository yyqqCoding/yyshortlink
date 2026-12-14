package lol.jobb.shortlink.domain.dto;

import java.util.List;

public record LinkBatchDTO(List<LinkCreateDTO> items) {
}
