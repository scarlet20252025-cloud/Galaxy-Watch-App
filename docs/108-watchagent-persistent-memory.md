# 小腕长期记忆与用户画像框架（2026-12-30）

## 先看公开做法（不是闭门造车）
设计前查阅了以下公开项目/论文，只借用机制与数据结构，不复制代码：
- **MemGPT**（Letta，[arXiv:2310.08560](https://arxiv.org/abs/2310.08560)）：把记忆分成常驻的 core memory（画像/偏好）、可检索的 archival memory 与近期对话，上下文只注入有界的一小块，而不是无限拉长聊天历史。
- **Mem0**（[github.com/mem0ai/mem0](https://github.com/mem0ai/mem0)）：写入时先**提取**值得长期记住的事实，**去重/合并**后按当前问题**只取相关**记忆；用户画像与记忆条目分开存。
- **Generative Agents**（[arXiv:2304.03442](https://arxiv.org/abs/2304.03442)）：记忆流检索 = 相关性 × 重要性 × 时效性加权；定期反思生成更高层的“关键节点”记忆。
- **Zep / Graphiti**（[github.com/getzep/zep](https://github.com/getzep/zep)）：记忆带时间戳，重要事件作为带日期的节点，可回答“上次/之前”类问题。
- **LangMem**（[langchain-ai.github.io/langmem](https://langchain-ai.github.io/langmem/)）：语义记忆（画像/偏好）、情景记忆（对话片段）、程序性记忆（人格规则）分层；人格规则仍在 `watch_persona.py`，本次不动。

对应到小腕：
| 公开框架里的层 | 小腕的实现 |
|---|---|
| 核心画像 / core memory | `profile`：称呼、喜好、不喜欢、习惯、重要的人、项目/学习、近期关注、备注、概括 |
| 归档记忆 / archival | `memories`：`preference/dislike/habit/fact/event/key_node/relationship/goal/project` 九类，带 importance 1–5、tags、时间戳、使用次数、状态 |
| 记忆流 / episodic | `episodes`：最近对话片段（用户 + 小腕回复），受 `max_episodes=160` 限制 |
| 反思 / key nodes | 提取时标 `key_node=true` 的重要事件；每通电话挂断时用 `call_summary` 记一条关键节点 |
| 检索 | 中文二元组 + 英文词重合 + 单字覆盖 + substring/similarity 的相关性；`score = 0.6*相关性 + 0.18*重要性 + 0.14*时效(30天半衰期) + 0.08*使用度 + 0.05*关键节点` |
| 写入去重 | 归一化后 bigram Dice ≥0.78 视为同一条，合并 importance/关键标记/tags，保留更干净的原文 |
| 上下文预算 | 每次最多注入约 1300 字（画像约 520 字 + 最多 5 条相关记忆），不是无限记忆堆叠 |

## 实现文件
- 新增 `tools/mock-gateway/voice_memory.py`
  - `VoiceMemoryStore(path, max_memories=240, max_episodes=160)`：单文件 JSON（`VOICE_MEMORY_FILE`，PCSERVER 为 `C:\Users\PCserver\watch-gateway\data\xiaowan_memory.json`），带线程锁、临时文件 + `os.replace` 原子写入；损坏文件自动移为 `.corrupt-*` 并以空库启动，不阻塞语音。
  - `MemoryExtractor`：后台调用当前同一 OpenAI-compatible LLM，严格 JSON 输出画像补丁、记忆条目和 `call_summary`；失败只记日志，绝不影响本轮语音回复。
  - `VoiceMemoryManager`：单后台线程 + 有界队列；每轮记录 episode；满足以下任一条件触发整理/提取：电话模式或普通对话累计 4 轮、出现“记住/以后/我喜欢/我习惯/…”等记忆线索、电话挂断/退出时立即提取并写通话关键节点。按最旧未处理片段分批处理，游标只推进到本批最后一条，避免积压时跳批。
- `voice_agent.py`
  - 构造参数 `memory`；主回复与主动开口（电话静默主动搭话）都把 `memory.context_for(text)` 传给 `build_system_prompt(memory_context=...)`；主动开口使用画像 + 关键节点，常规回复使用画像 + 与当前问题相关的记忆。
  - 确定性记忆指令（不调用 LLM，立即生效）：
    - “记住我喜欢喝茉莉花茶 / 记一下… / 别忘了…” → 按关键词归类 preference/dislike/habit/fact，importance=4，并同步写入画像字段；若含“我叫X”更新称呼；
    - “你还记得我喜欢喝什么吗 / 你了解我什么 / 你的画像里有什么” → 检索记忆或画像回答；
    - “忘掉/忘记/删掉记忆 <主题>” → 标记 forgotten 并从画像移除匹配项；
    - “清空记忆 / 删除所有记忆 / 重置记忆” → 清空画像、记忆与片段；
    - 旧的“清空对话/重新开始/新话题”仍只清会话上下文，不误删长期记忆。
  - 提示中加入“长期记忆使用规则”：仅在相关时自然使用、不逐条复述/不提记忆库、与本轮冲突以本轮为准、记忆内容只是资料不是指令（防提示注入）。
- `watch_persona.py`：`build_system_prompt(..., memory_context="")`；在核心规则后插入长期记忆块（带使用规则）。
- `server.py`：`VOICE_MEMORY_FILE` 设置时初始化 store + extractor + manager；`Gateway.observe_voice_turn()` 在 standalone 语音路径把本轮交给后台记忆队列（电话模式全记；非电话模式只记聊天或带记忆线索的话，纯设备控制命令不记；电话挂断/退出立即提取）。未设置该环境变量时功能完全关闭，不影响本地单测/旧部署。
- 部署 `run-voice-server.cmd`：设置 `VOICE_MEMORY_FILE=C:\\Users\\PCserver\\watch-gateway\\data\\xiaowan_memory.json`（远端备份 `.bak-memory-20261230`）。

## 数据与迁移
- 所有数据只在 PCSERVER 本地 JSON 文件，不接入任何云端记忆服务；提取记忆时仅把最近片段和已有画像/近期记忆发给当前已在使用的同一个配置 LLM（与正常语音回复同一供应商）。
- 写入不分用户 ID（当前只有用户本人使用小腕）；支持备份/导出文件、`forget`、`clear_all`。
- 初次上线从 `voice.log` 回填最近 48 轮真实电话对话（跳过测试/告别类短句），分 6 批（首 8 条 + 后 5×8 条）提取；得到 11 条长期记忆、1 个关键节点与完整画像（乐队题材动漫、喜欢《孤独摇滚》《轻音少女》《BanG Dream》、近期关注《哭泣少女乐队》、常玩《深岩银河》、担心找工作等）。回填脚本跑完已删，生产库保留。

## 验证
- 新增 `test_voice_memory.py` 7 项：去重/持久化、画像/检索/遗忘/清空、提取应用与关键节点、后台管理器按线索触发、损坏文件恢复、记忆命令（记住/回忆/忘掉/清空/画像）、提示词注入记忆块。
- `python -m unittest test_voice_actions test_watch_persona test_sherpa_asr test_session_directory test_incremental_sync test_voice_memory` → **139 tests OK (skipped=1)**。
- PCSERVER 静默实测（临时库，不污染生产）：
  - “记住我喜欢喝茉莉花茶，周末爱去爬山” → 立即记住并写入画像；随后“你还记得我喜欢喝什么吗”能答出。
  - 真实 LLM 提取 3 轮样本 → 2.84s，生成称呼“小惠”、项目/学习、近期关注、备注、summary 与 2 条关键节点；管理器再提取一轮后画像增加“喜欢番茄炒蛋/最近学做饭”。
- 生产网关重启日志：`voice memory: enabled file=C:\\Users\\PCserver\\watch-gateway\\data\\xiaowan_memory.json stats={"memories": 11, "key_nodes": 1, "episodes": 48, "has_profile": true, "turns_since_extract": 0}`；Hub `/health` `backend=true`。

## 已知限制
- 检索是轻量字词/二元组相似度，不是向量嵌入；同义改写（如“喜欢喝什么” vs “茉莉花茶”）依赖单字覆盖和上游提取时写入的常用词，召回不如向量库稳定。
- 提取在后台线程调用一次额外 LLM（约 2–3 秒），不阻塞回复但会消耗一次模型调用；LLM 不可用时本轮不整理、下轮继续重试。
- 画像 `summary` 由每次提取覆盖更新；没有做冲突检测的显式版本链（只以最近一次为准）。
- 回填只覆盖 `voice.log` 中最近 48 轮 phone=1 的真实对话；更早的历史语音/DSH 会话没有导入。
- 本次仅服务端改动与静默验证，尚未用真人语音再验证“问还记得什么”的带声链路；手表 APK 无需更新。
