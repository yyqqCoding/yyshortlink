package lol.jobb.shortlink.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import lol.jobb.shortlink.domain.ApiKey;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ApiKeyMapper extends BaseMapper<ApiKey> {
}
