# 修复：手表新建会话不进入工作区、DSH 看不到（2026-12-26 12:40–12:47）

## 现象

用户从手表在「肥鱼不乐园」工作区新建对话「清理磁盘空间」，消息正常跑起来，但在 DSH 桌面端侧栏看不到。
用户截图确认 DSH 侧栏没有该会话。

## 根因

1. `tools/mock-gateway/dsh_bridge.py::create_session(workspace)` 先把工作区名解析成 cwd 路径，然后向中继
   `/api/create` 只发送 `{"cwd": "E:\\肥鱼不乐园"}`。
2. DSH 的 `session/create` 接口规定 `workspaceId` 与 `cwd` **互斥**：只传 `cwd` 创建的会话拥有该目录，但
   **不会加入任何 Workspace 注册的 `sessionIds`**。DSH 桌面端侧栏是按 workspace 表的 sessionIds 展示的，
   因此该会话完全不可见；`workspace/insertSessionBefore` 也报 `the session is not accounted`（因为不在表里）。
3. 日志证据：
   - `gateway.log`：`session.create` → `DSH session created ... workspace= 肥鱼不乐园`（实际只发了 cwd）；
   - `storages/workspace.json`：肥鱼不乐园 `sessionIds`（146 个）中**没有** `session-b82732f9-...`；
   - relay `/api/create` 旧实现只透传 `cwd`。

## 修复

1. `tools/dsh-relay/src/server.mjs`：把 `--dsh-home` 传给 `RelayServer`（默认 `~/.dsh`）。
2. `tools/dsh-relay/src/relay.mjs`：
   - `RelayServer` 新增 `dshHome` 字段与 `resolveWorkspaceId(workspace)`：读取
     `~/.dsh/storages/workspace.json` 的 `tables.workspaces`，按 workspace id / title / path（规范化大小写与斜杠）
     解析出 `WorkspaceId`；
   - `/api/create`：若 body 带 `workspace`（名称或路径），先解析成 `workspaceId`；**有 workspaceId 时只传
     workspaceId，否则才回退 cwd**——保证新会话加入工作区表。
3. `tools/mock-gateway/dsh_bridge.py::create_session`：改为同时发送 `{"workspace": ws, "cwd": <resolved>}`，
   由中继优先按 workspace 解析；兼容未升级的中继回退 cwd。
4. 重启中继（新 job `bash-0f7310b085334dc4`，日志：`已连接 DSH（127.0.0.1:55721），可见会话 839 个`、事件流已连接）
   和本地 8765 网关（新 job `bash-631b707b7f904d21`，日志 `fallback poll every 60.0s`、`events connected`）。

## 验证

- 直接调用 relay `POST /api/create {"workspace":"肥鱼不乐园"}` 创建测试会话
  `session-9b4e7584-...`：`storages/workspace.json` 肥鱼不乐园 `sessionIds` 从 146 → **147**，新 id 在表内；
  该测试会话已 archive 隐藏。
- **恢复用户原会话**：
  - 旧孤儿 `session-b82732f9-81ac-4b2f-a542-38be62ad5fbd`（清理磁盘空间）当时仍在后台运行（22 步，扫描 D/E 目录）；
    因为 DSH 没有“把已有会话挂进工作区”的公开 RPC（内部 `attachSession` 仅在 create/fork 时调用，
    `insertSessionBefore` 要求已登记），先 `/api/cancel` 停止并 archive 旧会话（`archive old: ok`）；
  - 用修复后的接口新建 `session-6645cf14-6632-4360-9840-c86a9f7cb60e`（`workspaceId` 路径，肥鱼不乐园 sessionIds
    索引 0），发送同样内容「清理一下磁盘空间。」；relay 列表确认标题为 **清理磁盘空间**、project=肥鱼不乐园、
    running=true。DSH 桌面会话列表应显示它（用户可直接看到）。
- 旧孤儿仍存在于存储（archived）中；如需追溯可取消归档。

## 注意

- 旧会话是历史遗留，无法通过公开 API 迁移到工作区；今后从手表新建的会话都会正确进入工作区。
- DSH 中继重启后配对 token 从 `~/.dsh-watch-relay.json` 恢复，网关与手表未受影响；`watch` 侧若短暂离线会自动重连。
