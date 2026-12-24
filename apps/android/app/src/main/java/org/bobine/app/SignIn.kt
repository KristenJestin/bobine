package org.bobine.app

import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bobine.core.Account
import org.bobine.core.BobineCore
import org.bobine.core.CoreException

/** The brand's red, for what went wrong: the one colour beside the cream. */
val Danger = Color(0xFFF45246)

/**
 * The sign-in: the server's address (its name and version said once the field is left), the user,
 * the password. The password is the field's text while it is typed, handed to the core for the one
 * call, and cleared once the server accepted it; nothing else keeps it.
 */
class SignInModel(
    private val core: BobineCore,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    var address by mutableStateOf("")
    var user by mutableStateOf("")
    var password by mutableStateOf("")

    /** The server at [address]: its name and version, or why none answers. */
    var server by mutableStateOf<Result<String>?>(null)
        private set
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
        private set

    private var probed = ""

    /** Prefills the address with the last server's, off the main thread. */
    fun start() {
        scope.launch {
            val last = runCatching { withContext(io) { core.lastAddress() } }.getOrNull()
            if (address.isEmpty() && last != null) address = last
        }
    }

    /** Asks the address whether a Jellyfin server answers there, once per address. */
    fun probe() {
        val typed = address.trim()
        if (typed.isEmpty() || typed == probed) return
        probed = typed
        scope.launch {
            val found = runCatching { withContext(io) { core.probe(typed) } }
            if (address.trim() != typed) return@launch
            server = found.fold(
                { Result.success("${it.name} · Jellyfin ${it.version}") },
                { Result.failure(it) },
            )
        }
    }

    fun submit(onSignedIn: (Account) -> Unit) {
        if (busy) return
        busy = true
        error = null
        val typed = password
        scope.launch {
            val result = runCatching { withContext(io) { core.signIn(address.trim(), user.trim(), typed) } }
            busy = false
            result.fold(
                { account ->
                    password = ""
                    Log.i(TAG, "signed in")
                    onSignedIn(account)
                },
                { failure ->
                    Log.i(TAG, "the sign-in was refused")
                    error = (failure as? CoreException)?.message ?: "The sign-in failed."
                },
            )
        }
    }

    /** Says what it is, never what it holds. */
    override fun toString() = "SignInModel"

    private companion object {
        const val TAG = "Bobine"
    }
}

@Composable
fun SignInScreen(model: SignInModel, onSignedIn: (Account) -> Unit) {
    Box(
        Modifier.fillMaxSize().background(Ink).safeDrawingPadding().imePadding(),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            Modifier.padding(16.dp).widthIn(max = 420.dp).fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = Raised,
            border = BorderStroke(1.dp, Line),
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(28.dp).animateContentSize(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Image(painterResource(R.drawable.mark), contentDescription = "Bobine", Modifier.size(44.dp).landingMark())
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Connect to a server", color = Cream, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                    Text("Jellyfin for now.", color = Muted, fontSize = 13.sp)
                }
                Field(
                    "Server address",
                    model.address,
                    { model.address = it },
                    Modifier.testTag("address").onFocusChanged { if (!it.isFocused) model.probe() },
                    KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                )
                val server = model.server
                AnimatedVisibility(server != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                    if (server != null) ServerLine(server)
                }
                Field(
                    "Username",
                    model.user,
                    { model.user = it },
                    Modifier.testTag("user"),
                    KeyboardOptions(imeAction = ImeAction.Next),
                )
                Field(
                    "Password",
                    model.password,
                    { model.password = it },
                    Modifier.testTag("password"),
                    KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                    KeyboardActions(onGo = { model.submit(onSignedIn) }),
                    secret = true,
                )
                val error = model.error
                AnimatedVisibility(error != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                    Text(error.orEmpty(), color = Danger, fontSize = 13.sp)
                }
                val dimmed by animateFloatAsState(if (model.busy) 0.6f else 1f, label = "busy")
                Button(
                    onClick = { model.submit(onSignedIn) },
                    enabled = !model.busy,
                    modifier = Modifier.fillMaxWidth().alpha(dimmed).testTag("sign-in"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Cream,
                        contentColor = Ink,
                        disabledContainerColor = Cream,
                        disabledContentColor = Ink,
                    ),
                ) {
                    Text(if (model.busy) "Signing in…" else "Sign in", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun ServerLine(server: Result<String>) {
    val line = server.fold({ it }, { (it as? CoreException)?.message ?: "No server answers at this address." })
    val color = if (server.isSuccess) Cream else Danger
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(7.dp).background(color, CircleShape))
        Text(line, color = if (server.isSuccess) Muted else Danger, fontSize = 12.sp)
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier,
    keyboard: KeyboardOptions,
    actions: KeyboardActions = KeyboardActions.Default,
    secret: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier.fillMaxWidth(),
            singleLine = true,
            keyboardOptions = keyboard,
            keyboardActions = actions,
            visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            shape = RoundedCornerShape(10.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Cream,
                unfocusedBorderColor = Line,
                cursorColor = Cream,
                focusedTextColor = Cream,
                unfocusedTextColor = Cream,
            ),
        )
    }
}
