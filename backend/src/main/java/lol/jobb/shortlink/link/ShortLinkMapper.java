package lol.jobb.shortlink.link;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.*;
@Mapper public interface ShortLinkMapper extends BaseMapper<ShortLink>{
 @Select("select * from short_link where short_code=#{code} limit 1") ShortLink findByCode(String code);
}
