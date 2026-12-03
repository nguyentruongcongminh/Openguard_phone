package vn.openguard.phone.child

import android.app.admin.DeviceAdminReceiver

/**
 * Device Admin cua agent. Module 1 chi can dang ky de lay quyen force-lock
 * (DevicePolicyManager.lockNow se dung o module 2).
 */
class AdminReceiver : DeviceAdminReceiver()
