package lol.jobb.shortlink.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import lol.jobb.shortlink.domain.ShortLink;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ShortLinkMapper extends BaseMapper<ShortLink> {
}
