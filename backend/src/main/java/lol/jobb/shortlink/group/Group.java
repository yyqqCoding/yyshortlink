package lol.jobb.shortlink.group; import com.baomidou.mybatisplus.annotation.*; import lombok.Data; import java.time.*; @Data @TableName("link_group") public class Group { @TableId(type=IdType.AUTO) Long id; Long userId; String name; Integer isDefault; Integer sortOrder; LocalDateTime createdAt; LocalDateTime updatedAt; }

