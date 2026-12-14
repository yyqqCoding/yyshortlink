package lol.jobb.shortlink.service;

import lol.jobb.shortlink.domain.dto.LinkCreateDTO;
import lol.jobb.shortlink.domain.vo.LinkVO;

import java.util.List;
import java.util.Map;

/** 短链管理。 */
public interface ILinkService {
    LinkVO detail(long id);

    LinkVO create(LinkCreateDTO req);

    List<LinkVO> batch(List<LinkCreateDTO> requests);

    Map<String, Object> list(Long group, String search, String status, int page, int size);

    LinkVO update(long id, Map<String, Object> req);

    Map<String, Integer> change(List<Long> ids, String operation, Long group, Integer status);
}
