package io.github.xxd763795151.fsconsole.security;

import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.stereotype.Service;

import java.util.Collection;

/**
 * 用户被禁用、重置密码或角色权限变更后，使其现有会话失效。
 */
@Service
public class SessionService {

    private final SessionRegistry registry;

    public SessionService(SessionRegistry registry) {
        this.registry = registry;
    }

    public void register(String sessionId, LoginUser user) {
        registry.registerNewSession(sessionId, user);
    }

    public int expireUser(Long userId) {
        return expireUsers(java.util.List.of(userId));
    }

    public int expireUsers(Collection<Long> userIds) {
        int count = 0;
        for (Object principal : registry.getAllPrincipals()) {
            if (principal instanceof LoginUser user && userIds.contains(user.getId())) {
                for (SessionInformation info : registry.getAllSessions(principal, false)) {
                    info.expireNow();
                    count++;
                }
            }
        }
        return count;
    }

    public int onlineUserCount() {
        return (int) registry.getAllPrincipals().stream()
                .filter(p -> !registry.getAllSessions(p, false).isEmpty()).count();
    }
}
