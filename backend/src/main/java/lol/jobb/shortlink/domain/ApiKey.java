package lol.jobb.shortlink.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@TableName("api_key")
public class ApiKey {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String name;
    private byte[] keyHash;
    private String keyPrefix;
    private Integer scope;
    private Integer status;
    private LocalDateTime expireAt;
    private LocalDateTime revokedAt;
}
