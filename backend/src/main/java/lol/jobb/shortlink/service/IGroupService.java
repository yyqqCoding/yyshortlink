package lol.jobb.shortlink.service;

import lol.jobb.shortlink.domain.vo.GroupVO;

import java.util.List;
import java.util.Map;

/** 短链分组。 */
public interface IGroupService {
    void createDefault(long user);

    long defaultId(long user);

    void owned(long user, long group);

    List<GroupVO> list();

    GroupVO create(String name);

    GroupVO rename(long id, String name);

    Map<String, Object> delete(long id);

    void reorder(List<Long> ids);
}
