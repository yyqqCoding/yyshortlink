package lol.jobb.shortlink.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import lol.jobb.shortlink.domain.Group;
import lol.jobb.shortlink.domain.vo.GroupVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface GroupMapper extends BaseMapper<Group> {

    @Select("select id from link_group where user_id=#{userId} and is_default=1")
    Long findDefaultId(@Param("userId") long userId);

    @Select("select id from link_group where user_id=#{userId} and is_default=0")
    List<Long> findSortableIds(@Param("userId") long userId);

    @Select("select coalesce(max(sort_order),0)+1 from link_group where user_id=#{userId}")
    int nextOrder(@Param("userId") long userId);

    @Select("select g.id,g.name,g.is_default,g.sort_order,count(l.id) link_count "
            + "from link_group g left join short_link l on l.group_id=g.id and l.deleted_at is null "
            + "where g.user_id=#{userId} group by g.id order by g.is_default desc,g.sort_order,g.id")
    List<GroupVO> listWithCounts(@Param("userId") long userId);

    @Select("select g.id,g.name,g.is_default,g.sort_order,"
            + "(select count(*) from short_link where group_id=g.id and deleted_at is null) link_count "
            + "from link_group g where g.id=#{id} and g.user_id=#{userId}")
    GroupVO detail(@Param("id") long id, @Param("userId") long userId);
}
