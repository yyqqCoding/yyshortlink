package lol.jobb.shortlink.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@TableName("export_task")
public class ExportTask {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String exportType;
    private String queryParams;
    private String status;
    private Long exportedRows;
    private String filePath;
    private Long fileSize;
    private String errorMessage;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private LocalDateTime expireAt;
}
