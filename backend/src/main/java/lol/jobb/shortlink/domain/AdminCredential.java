package lol.jobb.shortlink.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("admin_credential")
public class AdminCredential {

    @TableId(type = IdType.INPUT)
    private Integer singletonId;
    private Long userId;
    private String username;
    private String passwordHash;
    private String sessionVersion;
}
