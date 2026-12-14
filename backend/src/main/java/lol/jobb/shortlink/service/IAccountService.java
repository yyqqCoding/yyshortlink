package lol.jobb.shortlink.service;

import java.util.Map;

/** 管理员账号。 */
public interface IAccountService {
    Map<String, Object> currentProfile();

    void initialize(String username, String password);

    long authenticate(String username, String password, String address);

    void changePassword(long user, String current, String next);
}
