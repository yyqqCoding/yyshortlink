package lol.jobb.shortlink.domain.vo;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Data;

@Data
public class GroupVO {

    @JsonSerialize(using = ToStringSerializer.class)
    private Long id;
    private String name;
    private Integer isDefault;
    private Integer sortOrder;
    private Long linkCount;
}
