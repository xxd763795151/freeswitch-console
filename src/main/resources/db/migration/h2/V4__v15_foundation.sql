-- V1.5 权限与基础索引（H2 / MySQL 共用相同语句）

INSERT INTO sys_permission (code, name, category, sort) VALUES
('profile:control',      'Profile 运行态控制',     'SIP 管理', 46),
('gateway:control',      '网关运行态操作',         'SIP 管理', 47),
('registration:control', '清理 SIP 注册',          'SIP 管理', 48),
('command:template',     '管理命令模板',           '运维控制台', 63),
('trace:view',           '查看通话追踪/SIP Trace', '日志', 71),
('trace:control',        '开启/停止追踪',          '日志', 72),
('alarm:view',           '查看告警',               '监控', 81),
('alarm:manage',         '管理告警规则/维护模式',  '监控', 82),
('diagnose:run',         '执行诊断工具',           '运维工具', 85),
('task:view',            '查看运维任务',           '任务中心', 86),
('task:execute',         '创建批量任务',           '任务中心', 87),
('task:change',          '创建状态变更批量任务',   '任务中心', 88);

INSERT INTO sys_role_permission (role_id, permission_id)
SELECT r.id, p.id FROM sys_role r, sys_permission p
WHERE r.code IN ('SUPER_ADMIN', 'OPS_ADMIN')
  AND p.code IN ('profile:control', 'gateway:control', 'registration:control', 'command:template', 'trace:view',
                 'trace:control', 'alarm:view', 'alarm:manage', 'diagnose:run', 'task:view', 'task:execute',
                 'task:change');

INSERT INTO sys_role_permission (role_id, permission_id)
SELECT r.id, p.id FROM sys_role r, sys_permission p
WHERE r.code = 'READ_ONLY'
  AND p.code IN ('alarm:view', 'task:view');

-- 原始命令中的 sofia 运行态操作改为需要对应功能权限；已有 command:execute 的自定义角色补授，保持升级前的能力
INSERT INTO sys_role_permission (role_id, permission_id)
SELECT rp.role_id, p.id
FROM sys_role_permission rp
JOIN sys_permission ep ON ep.id = rp.permission_id AND ep.code = 'command:execute'
JOIN sys_role r ON r.id = rp.role_id AND r.code NOT IN ('SUPER_ADMIN', 'OPS_ADMIN', 'READ_ONLY')
JOIN sys_permission p ON p.code IN ('profile:control', 'gateway:control', 'registration:control', 'trace:view',
                                    'trace:control');

CREATE INDEX idx_fs_command_history_mode ON fs_command_history (mode, created_at);
