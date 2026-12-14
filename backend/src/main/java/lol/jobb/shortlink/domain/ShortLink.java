package lol.jobb.shortlink.domain;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Data;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

@Data
@TableName("short_link")
public class ShortLink {

    @TableId(type = IdType.AUTO)
    @JsonSerialize(using = ToStringSerializer.class)
    private Long id;

    @JsonSerialize(using = ToStringSerializer.class)
    private Long userId;

    @JsonSerialize(using = ToStringSerializer.class)
    private Long groupId;
    private String shortCode;
    private String targetUrl;
    private String name;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String remark;
    private Integer status;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime expireAt;
    private LocalDateTime deletedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public String getEffectiveStatus() {
        if (status == 2) {
            return "DELETED";
        }
        if (status == 0) {
            return "DISABLED";
        }
        boolean expired = expireAt != null && !expireAt.isAfter(LocalDateTime.now(ZoneOffset.UTC));
        return expired ? "EXPIRED" : "ACTIVE";
    }
}
