package io.github.xxd763795151.fsconsole.security;

import org.springframework.security.core.CredentialsContainer;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.io.Serial;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 登录用户。权限与节点范围在登录时计算；角色/权限变更时平台会使该用户会话失效，强制重新登录。
 */
public class LoginUser implements UserDetails, CredentialsContainer {

    @Serial
    private static final long serialVersionUID = 1L;

    private final Long id;
    private final String username;
    private final String displayName;
    private String passwordHash;
    private final boolean enabled;
    private boolean mustChangePassword;
    private final Set<String> roles;
    private final Set<String> permissions;
    /** true 表示可访问全部节点。 */
    private final boolean allNodes;
    /** allNodes=false 时可访问的节点分组。 */
    private final Set<Long> groupIds;

    public LoginUser(Long id, String username, String displayName, String passwordHash, boolean enabled,
                     boolean mustChangePassword, Set<String> roles, Set<String> permissions,
                     boolean allNodes, Set<Long> groupIds) {
        this.id = id;
        this.username = username;
        this.displayName = displayName;
        this.passwordHash = passwordHash;
        this.enabled = enabled;
        this.mustChangePassword = mustChangePassword;
        this.roles = Set.copyOf(roles);
        this.permissions = Set.copyOf(permissions);
        this.allNodes = allNodes;
        this.groupIds = Set.copyOf(groupIds);
    }

    public Long getId() {
        return id;
    }

    public String getDisplayName() {
        return displayName;
    }

    public Set<String> getRoles() {
        return roles;
    }

    public Set<String> getPermissions() {
        return permissions;
    }

    public boolean hasPermission(String code) {
        return permissions.contains(code);
    }

    public boolean isAllNodes() {
        return allNodes;
    }

    public Set<Long> getGroupIds() {
        return groupIds;
    }

    public boolean isMustChangePassword() {
        return mustChangePassword;
    }

    public void setMustChangePassword(boolean mustChangePassword) {
        this.mustChangePassword = mustChangePassword;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        List<GrantedAuthority> list = new java.util.ArrayList<>();
        permissions.forEach(p -> list.add(new SimpleGrantedAuthority(p)));
        roles.forEach(r -> list.add(new SimpleGrantedAuthority("ROLE_" + r)));
        return list;
    }

    @Override
    public String getPassword() {
        return passwordHash;
    }

    @Override
    public String getUsername() {
        return username;
    }

    @Override
    public boolean isEnabled() {
        return enabled;
    }

    @Override
    public void eraseCredentials() {
        this.passwordHash = null;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof LoginUser other && Objects.equals(id, other.id);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(id);
    }

    @Override
    public String toString() {
        return "LoginUser{id=" + id + ", username=" + username + "}";
    }
}
