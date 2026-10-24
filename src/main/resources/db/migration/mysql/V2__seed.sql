-- 权限定义与内置角色（H2 / MySQL 共用相同语句）

INSERT INTO sys_permission (code, name, category, sort) VALUES
('dashboard:view',    '查看工作台',        '工作台', 10),
('node:view',         '查看节点',          '节点管理', 20),
('node:create',       '新增节点',          '节点管理', 21),
('node:update',       '编辑节点',          '节点管理', 22),
('node:delete',       '删除节点',          '节点管理', 23),
('node:connect',      'ESL 连接控制',      '节点管理', 24),
('group:manage',      '管理节点分组',      '节点管理', 25),
('call:view',         '查看实时通话',      '通话管理', 30),
('call:hangup',       '挂断通话',          '通话管理', 31),
('call:transfer',     '转接通话',          '通话管理', 32),
('call:control',      '保持/录音控制',     '通话管理', 33),
('call:setvar',       '修改 Channel 变量', '通话管理', 34),
('profile:view',      '查看 Sofia Profile', 'SIP 管理', 40),
('gateway:view',      '查看 SIP 网关',     'SIP 管理', 41),
('registration:view', '查看 SIP 注册',     'SIP 管理', 42),
('module:view',       '查看模块',          '模块管理', 50),
('module:load',       '加载模块',          '模块管理', 51),
('module:unload',     '卸载模块',          '模块管理', 52),
('command:execute',   '执行命令',          '运维控制台', 60),
('command:dangerous', '执行高风险命令',    '运维控制台', 61),
('command:history',   '查看全部命令历史',  '运维控制台', 62),
('log:view',          '查看实时日志',      '日志', 70),
('monitor:view',      '查看监控',          '监控', 80),
('audit:view',        '查看操作审计',      '系统管理', 90),
('user:manage',       '用户管理',          '系统管理', 91),
('role:manage',       '角色权限管理',      '系统管理', 92),
('setting:manage',    '系统设置',          '系统管理', 93);

INSERT INTO sys_role (code, name, description, builtin, all_nodes, created_at) VALUES
('SUPER_ADMIN', '超级管理员', '拥有平台全部管理权限', TRUE, TRUE, CURRENT_TIMESTAMP),
('OPS_ADMIN',   '运维管理员', '日常运维，高风险操作需单独授权', TRUE, TRUE, CURRENT_TIMESTAMP),
('READ_ONLY',   '只读用户',   '只能查询，不允许修改 FreeSWITCH 运行状态', TRUE, TRUE, CURRENT_TIMESTAMP);

INSERT INTO sys_role_permission (role_id, permission_id)
SELECT r.id, p.id FROM sys_role r, sys_permission p WHERE r.code = 'SUPER_ADMIN';

INSERT INTO sys_role_permission (role_id, permission_id)
SELECT r.id, p.id FROM sys_role r, sys_permission p
WHERE r.code = 'OPS_ADMIN'
  AND p.code NOT IN ('user:manage', 'role:manage', 'setting:manage', 'command:dangerous', 'module:unload');

INSERT INTO sys_role_permission (role_id, permission_id)
SELECT r.id, p.id FROM sys_role r, sys_permission p
WHERE r.code = 'READ_ONLY'
  AND p.code IN ('dashboard:view', 'node:view', 'call:view', 'profile:view', 'gateway:view',
                 'registration:view', 'module:view', 'log:view', 'monitor:view');
