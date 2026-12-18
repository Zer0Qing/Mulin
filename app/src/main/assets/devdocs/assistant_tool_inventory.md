# 助手工具清单、适用范围与授权

## 怎样确认当前能用哪些工具

此清单按应用启动注册、本地工具分类、内置技能和 Agent 专属工具编写。实际调用以当前请求的工具定义、工具白名单、权限和入口为准。普通对话可用 `find_tools` 按能力关键词查找本轮可加载的工具，命中后下一轮可调；调用时以新的参数结构为准。MCP、插件、用户技能和 OAuth 连接器仅在当前连接、安装、启用、绑定与审批允许时可用。只看到目录时先查可用状态，再执行。若当前入口没有工具，提供具体页面路径，由用户决定操作。

## 基础计算、文本、联网与资料读取

时间和计算 `get_current_time`、`calculator`，连通测试 `echo`。文本处理 `url_encode`、`url_decode`、`base64_encode`、`base64_decode`、`hash_text`、`generate_uuid`、`random_number`、`json_pretty`、`generate_password`。只对用户提供的数据应用相应格式处理，勿把密码明文加入后续上下文。

公开信息 `web_search`、`web_fetch`、`arxiv_search`、`http_get`、`http_post`、`parse_link`。联网先确认搜索配置；提交表单或向外部地址发送数据前确认目的和授权。`ping_host`、`dns_lookup`、`get_public_ip` 只诊断当前网络，结果需按真实可达性解读。`translate` 需要可用模型。

## 对话、助手、知识库和记忆管理

`search_conversation`、`session_list`、`session_read` 在可读范围内查找会话。`session_rename`、`session_move_folder`、`session_archive`、`session_delete` 更改会话前确认目标；删除按应用审批。`assistant_manage_list` 可查助手。`assistant_manage_create` 仅接受名称、人设和可选标识。新助手默认仅能查找工具，未启用技能。`assistant_manage_update_persona` 需要用户确认。配置模型、知识与权限时，引导到助手详情。删除助手须由用户在助手列表长按目标，选择删除并确认。

`knowledge_search` 查片段，`knowledge_list_docs` 列文档，`knowledge_read_doc` 按已知标识读文档；`knowledge_create_kb`、`knowledge_delete_kb`、`knowledge_delete_doc` 管理用户库和资料，确认范围和后果后执行。内置产品帮助只用 `knowledge_search` 的 `internal_only=true`，默认用户库检索不会返回产品资料。

`search_memory`、`save_memory`、`pin_memory`、`unpin_memory`、`delete_memory`、`recall_experience`、`record_experience`、`memory_config_get`、`memory_config_set`、`remember_preference` 按助手、空间、会话和用户授权生效。按照用户明确意图记住长期偏好；删除前先找正确记录。外部入口和子任务的记忆写入口受限。`get_token_usage`、`tool_status`、`current_status` 查实际统计、工具与状态；真实的请求账单以供应商为准。

## 定时、通知、记录、协作和任务

`scheduled_task_create`、`scheduled_task_list`、`scheduled_task_update`、`scheduled_task_delete`、`scheduled_task_execute`、`scheduled_task_get_history` 用于定时任务。`schedule_reminder`、`cancel_reminder`、`list_reminders` 管理提醒。`notify` 本机通知需系统许可。`proactive_message_wish` 和 `note_thought` 记录或配置相应主动消息需求，真实投递受主动权限与调度影响。

`quick_note_add`、`quick_note_list`、`quick_note_get`、`quick_note_update`、`quick_note_delete`、`quick_note_pin` 管理快速记录。`resource_add`、`resource_list`、`resource_search`、`resource_get`、`resource_delete` 管理资源，不等于知识库。`todo_write` 管理清单；`task_plan`、`update_plan_step` 管理当前工作计划。写操作前确认当前对象和归属。

`delegate_agent` 委派给已启用助手，`subagent_task`、`subagent_run`、`subagent_close` 管理子任务和线程；`agent_phone`、`channel_reply`、`channel_pass`、`channel_read_context` 按相应协作或群聊上下文使用。Agent 前台另有 `react_message`、`launch_mission`、`steer_mission`、`mission_status`、`offer_choices`、`create_routine`、`create_watcher`、`watch_github_pr`、`upsert_goal`、`update_goal_milestone`。任务状态以实际回执为准，同一任务重试前先查状态。群聊工具面按成员和群聊策略确定；小窗、渠道、后台任务、A2A 等入口各有独立许可。

## 文件、工作区、脚本与生成产物

应用沙盒技能 `read_file`、`write_file`、`list_dir`、`delete_file`、`file_exists`、`file_download`。公开文件和系统选择器 `read_user_file`、`read_public_file`、`list_public_files`、`save_to_downloads`、`create_download`、`parse_pdf`。只有获准的具体文件可读。路径和文件名从系统选择或工具结果确定。解析扫描件需 OCR，特殊编码或加密文档可能失败。

工作区工具 `workspace_list`、`workspace_read`、`workspace_write`、`workspace_edit`、`workspace_generate_file`、`workspace_grep`、`workspace_delete`、`workspace_mkdir`、`workspace_move`、`workspace_copy`、`workspace_mounts` 只在当前绑定和获准路径有效。优先列出或读取再修改，生成或复制完成后检查产物，不在共享上下文暴露私有路径或内容。

`execute_javascript` 在应用脚本环境中执行。`execute_node_script` 与 `execute_python_script` 在安装并自检通过的运行时执行，需要审批。`execute_shell`、`terminal_exec`、`terminal_job_start`、`terminal_job_status`、`terminal_job_kill`、`terminal_job_list` 是应用沙盒终端能力。`termux_exec` 需要外装 Termux 和允许远程执行，权限和副作用由端侧确认。`runtime_selfcheck`、`platform_selfcheck` 用于确认真实就绪。云电脑需要用户绑定并授权对应计算节点，当前任务具备相应目标和工具才可执行。

## 媒体、展示卡、页面入口

`generate_image`、`generate_video`、`generate_qr_code` 分别生成图片、视频、二维码。图像和视频取决于创作模型和供应商。`speak_text`、`send_voice`、`list_cloned_voices` 走已配置语音和音色端；`list_stickers`、`send_sticker` 依赖可用表情包。`show_card`、`update_card_data`、`render_data` 用于卡片和结构化展示，核对返回的卡片及产物状态。`suggest_native_page` 可给模型设置、Agent 设置、定时任务、运行诊断、产物中心或权限内的单个任务和产物生成可点入口，用户选择打开。其余页面给真实导航路径。

## 浏览器、系统和手机工具

应用内浏览器 `browser_navigate`、`browser_click`、`browser_type`、`browser_extract`、`browser_scroll_bottom`、`browser_get_html`、`browser_snapshot`、`browser_screenshot` 受目标页面、网络和当前浏览器状态限制，涉及账号、表单和对外操作时按审批。

`get_weather`、`get_location`、`open_maps` 依天气服务与位置授权；`calendar_today`、`add_calendar_event`、`update_calendar_event`、`delete_calendar_event` 依日历权限。`set_alarm`、`set_timer` 走系统应用能力。`send_email`、`send_sms`、`make_phone_call`、`share_text`、`open_url`、`add_contact`、`get_contacts_list`、`get_contacts_count` 会受系统授权、确认或目标应用限制。核实收件人、目标号码和内容；仅打开系统页面不代表已发送。

`clipboard_read`、`clipboard_write`、`screen_time`、`phone_context`、`get_recent_notifications`、`get_foreground_app`、`list_installed_apps`、`app_list`、`open_app`、`app_launch`、`app_settings`、`open_system_setting` 依宿主、前台和系统权限。`app_force_stop`、`app_clear_data`、`app_uninstall` 属高影响操作，审批前明确目标。`get_wifi_info`、`get_bluetooth_devices`、`get_network_info`、`toggle_wifi`、`toggle_bluetooth`、`toggle_flashlight`、`set_brightness`、`get_brightness`、`set_volume`、`get_volume`、`vibrate` 可用性因 Android 版本和硬件而异。`get_device_info`、`get_battery_info`、`get_storage_info`、`get_memory_info`、`get_display_info`、`get_cpu_info`、`get_sensors_list` 用于只读状态核对。

## 屏幕控制与自动化

`screen_permission_status`、`screen_open_settings` 检查或打开授权入口。`screen_read`、`screen_current_app`、`screen_tap`、`screen_tap_text`、`screen_swipe`、`screen_swipe_path`、`screen_pinch`、`screen_input`、`screen_open_notifications`、`screen_wait`、`screen_back`、`screen_home` 由当前授权通道完成。`ui_get_page_info`、`ui_get_current_app`、`ui_screenshot`、`ui_click`、`ui_long_press`、`ui_swipe`、`ui_set_text`、`ui_back`、`ui_home`、`ui_global_action` 需可用无障碍。按当前屏幕内容和用户授权执行，再读结果核对。`screen_muse_local_debug` 属调试入口，不作为通用产品能力承诺。

`ui_agent` 用视觉分步，不保证每个 App 或系统弹窗可控。`virtual_screen`、`virtual_screen_input` 需要设备命令通道；`automation_workflow` 依录制步骤与已授权通道。`device_shell` 按设备策略，仅能执行许可的命令；`settings_get`、`settings_put`、`am_start`、`list_packages`、`logcat_tail`、`input_inject`、`network_toggle` 依系统版本、Shizuku 或 Root 授权及工具实际策略。调试输出可能包含隐私，操作或传输按明确批准。

## 外部消息、插件、技能、MCP、OAuth

`channel_list` 先确认链接的渠道，`send_channel_message`、`relay_channel_message` 发送前确认目标和权限。`connector_list`、`call_connector` 分别查看并调用当前已授权的 OAuth 连接器。`mcp_mgmt_list`、`mcp_mgmt_configure`、`mcp_mgmt_remove`、`mcp_mgmt_bind_assistant`、`mcp_mgmt_reconnect` 操作 MCP 连接和助手绑定，需要当前入口的工具与许可，具体功能以服务器暴露为准。

`plugin_market_search`、`plugin_market_install`、`plugin_market_uninstall`、`plugin_market_set_enabled` 管理插件。检查来源、签名和授权后再激活；`author_plugin` 先产出草稿。`install_skill`、`list_skills`、`skill_resource`、`uninstall_skill`、`disable_skill`、`enable_skill`、`update_skill` 以及 `skill_manage_list`、`skill_manage_toggle`、`skill_manage_delete` 管理可访问的技能；受保护的内置技能有独立规则。新增本地工具和字段以当前工具注册与定义为准。
