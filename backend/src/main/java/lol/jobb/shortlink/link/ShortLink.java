package lol.jobb.shortlink.link;
import com.baomidou.mybatisplus.annotation.*;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Data;
import java.time.*;
@Data @TableName("short_link")
public class ShortLink {
 @TableId(type=IdType.AUTO) @JsonSerialize(using=ToStringSerializer.class) private Long id;
 @JsonSerialize(using=ToStringSerializer.class) private Long userId;
 @JsonSerialize(using=ToStringSerializer.class) private Long groupId;
 private String shortCode;private String targetUrl;private String name;private String remark;
 private Integer status;private LocalDateTime expireAt;private LocalDateTime deletedAt;private LocalDateTime createdAt;private LocalDateTime updatedAt;
 public String getEffectiveStatus(){return status==2?"DELETED":status==0?"DISABLED":expireAt!=null&&!expireAt.isAfter(LocalDateTime.now(ZoneOffset.UTC))?"EXPIRED":"ACTIVE";}
}
