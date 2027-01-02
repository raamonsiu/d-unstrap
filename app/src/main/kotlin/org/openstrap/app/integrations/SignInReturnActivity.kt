package org.openstrap.app.integrations

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import org.openstrap.app.MainActivity
import org.openstrap.app.OpenStrapApp

/**
 * Where a platform's sign-in page comes back to ([Integrations.returnAddress]). It shows nothing: it hands the address
 * on and brings the app back as it was left. Any app can open it, so the platform checks that it asked for the sign-in.
 */
class SignInReturnActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent?.data?.let { (application as OpenStrapApp).container.integrations.returned(it) }
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }
}
