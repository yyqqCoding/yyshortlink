package lol.jobb.shortlink.service;

import jakarta.servlet.http.HttpServletRequest;
import lol.jobb.shortlink.auth.Actor;

/** API 密钥与访问配额。 */
public interface IKeyService {
    Actor authenticate(HttpServletRequest request);

    void limit(String name, int max, int cost);

    Object create(String name, String permission, String expires);

    Object list(int page, int size);

    void revoke(long id);
}
