package lol.jobb.shortlink.domain.dto;

import java.time.LocalDate;

public record AnalyticsScope(String type, long id, long user, LocalDate start, LocalDate end) {
}
