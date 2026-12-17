package me.rerere.rikkahub.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 租户管理员角色判定回归。
 *
 * 钉住口径：仅 `owner` / `admin`（trim + lowercase 后）放行；空值、空白、`member`
 * 与未知值一律按最小权限拒绝，与 Web 端 `isTenantAdminRole` 同源。
 */
class LyfclawTenantRoleTest {

    @Test
    fun `owner 放行`() {
        assertTrue(isTenantAdminRole("owner"))
    }

    @Test
    fun `admin 放行`() {
        assertTrue(isTenantAdminRole("admin"))
    }

    @Test
    fun `大小写与首尾空白归一化后放行`() {
        assertTrue(isTenantAdminRole("  OWNER  "))
        assertTrue(isTenantAdminRole(" Admin "))
    }

    @Test
    fun `member 拒绝`() {
        assertFalse(isTenantAdminRole("member"))
    }

    @Test
    fun `空值与空白拒绝`() {
        assertFalse(isTenantAdminRole(null))
        assertFalse(isTenantAdminRole(""))
        assertFalse(isTenantAdminRole("   "))
    }

    @Test
    fun `未知角色拒绝`() {
        assertFalse(isTenantAdminRole("superuser"))
        assertFalse(isTenantAdminRole("ownerx"))
        assertFalse(isTenantAdminRole("administrator"))
    }
}
