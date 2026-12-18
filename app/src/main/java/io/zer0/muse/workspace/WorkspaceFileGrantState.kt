package io.zer0.muse.workspace

/** 会话对某个工作区文件的读取授权状态，只读查询的结果，不读取文件本身。 */
internal enum class WorkspaceFileGrantState {
    /** 会话未限定为单文件临时授权，由目录范围决定。 */
    UNRESTRICTED,

    /** 单文件临时授权有效且指向该文件。 */
    ACTIVE,

    /** 单文件临时授权已撤回、已过期或指向其他文件。 */
    REVOKED,
}
