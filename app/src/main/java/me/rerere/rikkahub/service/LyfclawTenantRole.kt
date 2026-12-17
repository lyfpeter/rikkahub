package me.rerere.rikkahub.service

/**
 * 租户管理员角色判定（与 Web 端 `isTenantAdminRole` 同口径）。
 *
 * 只认后端 `GET /api/tenant/me` 返回的 `role`，大小写与首尾空白归一化后仅放行
 * `owner` / `admin`；空值、`member` 与未知值一律按最小权限拒绝。
 */
fun isTenantAdminRole(role: String?): Boolean {
    val normalized = role?.trim()?.lowercase()
    return normalized == "owner" || normalized == "admin"
}
