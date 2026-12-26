package com.example.ui.screens

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.EnhancedEncryption
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.KeyOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import com.example.R
import com.example.data.auth.BiometricAuthHelper
import com.example.data.sources.VaultEntryRecord
import com.example.data.sources.VaultLocation
import com.example.ui.theme.CinemaAmber
import com.example.ui.theme.CinemaAmberContainer
import com.example.ui.theme.CloudCyan
import com.example.ui.theme.ObsidianBase
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceElevated
import com.example.ui.theme.ReelCoral
import com.example.ui.viewmodel.MoveToVaultPickerState
import com.example.ui.viewmodel.PendingVaultEncryptionConfirmState
import com.example.ui.viewmodel.VaultStorageTarget
import com.example.ui.viewmodel.VaultUnlockPromptState

@Composable
fun CreateEncryptedFolderDialog(
    storageTargets: List<VaultStorageTarget> = emptyList(),
    initialTargetId: String? = null,
    onDismiss: () -> Unit,
    onConfirm: (name: String, password: String, rememberPassword: Boolean, selectedTarget: VaultStorageTarget?) -> Unit
) {
    var folderName by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var rememberPassword by rememberSaveable { mutableStateOf(true) }
    var showPassword by remember { mutableStateOf(false) }
    var selectedTargetId by remember(storageTargets, initialTargetId) {
        mutableStateOf(
            storageTargets.firstOrNull { it.id == initialTargetId }?.id
                ?: storageTargets.firstOrNull()?.id
        )
    }

    val selectedTarget = storageTargets.firstOrNull { it.id == selectedTargetId }
    val passwordsMatch = password.isNotEmpty() && password == confirmPassword
    val isValid = folderName.trim().isNotEmpty() && password.length >= 4 && passwordsMatch

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianSurfaceElevated,
        icon = { Icon(Icons.Rounded.EnhancedEncryption, contentDescription = null, tint = CinemaAmber) },
        title = { Text(stringResource(R.string.vault_create_dialog_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.vault_create_dialog_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (storageTargets.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.vault_target_storage_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = CinemaAmber,
                            fontWeight = FontWeight.SemiBold
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(storageTargets, key = { it.id }) { target ->
                                val isSelected = target.id == selectedTarget?.id
                                FilterChip(
                                    selected = isSelected,
                                    onClick = { selectedTargetId = target.id },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = if (target.isUsb) Icons.Rounded.Usb else Icons.Rounded.PhoneAndroid,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = target.label,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = CinemaAmberContainer,
                                        selectedLabelColor = CinemaAmber
                                    ),
                                    modifier = Modifier.testTag("create_vault_target_${target.id}")
                                )
                            }
                        }
                        selectedTarget?.subtitle?.takeIf { it.isNotBlank() }?.let { sub ->
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.labelSmall,
                                color = CloudCyan,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = folderName,
                    onValueChange = { folderName = it },
                    label = { Text(stringResource(R.string.vault_name_label)) },
                    placeholder = { Text("Gizli_Kasa") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("create_vault_name_input")
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.vault_password_label)) },
                    singleLine = true,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "Şifreyi göster/gizle"
                            )
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("create_vault_password_input")
                )
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it },
                    label = { Text(stringResource(R.string.vault_password_confirm_label)) },
                    singleLine = true,
                    isError = confirmPassword.isNotEmpty() && !passwordsMatch,
                    supportingText = if (password.isNotEmpty() && password.length < 4) {
                        { Text(stringResource(R.string.vault_pw_min_length_error)) }
                    } else if (confirmPassword.isNotEmpty() && !passwordsMatch) {
                        { Text(stringResource(R.string.vault_pw_mismatch_error)) }
                    } else null,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("create_vault_password_confirm_input")
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { rememberPassword = !rememberPassword }
                        .testTag("create_vault_remember_checkbox")
                ) {
                    Checkbox(
                        checked = rememberPassword,
                        onCheckedChange = { rememberPassword = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = CinemaAmber,
                            checkmarkColor = ObsidianBase
                        )
                    )
                    Text(
                        text = stringResource(R.string.vault_remember_password_label),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(folderName.trim(), password, rememberPassword, selectedTarget) },
                enabled = isValid,
                colors = ButtonDefaults.buttonColors(
                    containerColor = CinemaAmber,
                    contentColor = ObsidianBase
                ),
                modifier = Modifier.testTag("create_vault_confirm_button")
            ) {
                Text(stringResource(R.string.vault_create_confirm), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

/**
 * Explicit prompt shown whenever encrypting files into a vault, asking the user whether
 * original files should be deleted from their source location or kept intact.
 */
@Composable
fun EncryptOriginalsChoiceDialog(
    state: PendingVaultEncryptionConfirmState,
    onKeepOriginals: () -> Unit,
    onDeleteOriginals: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianSurfaceElevated,
        icon = { Icon(Icons.Rounded.EnhancedEncryption, contentDescription = null, tint = CinemaAmber) },
        title = { Text(stringResource(R.string.vault_encrypt_choice_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(
                        R.string.vault_encrypt_choice_desc,
                        state.items.size,
                        state.location.name,
                        state.location.storageLabel
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Option 1: Encrypt & Keep Originals
                Surface(
                    onClick = onKeepOriginals,
                    shape = RoundedCornerShape(14.dp),
                    color = ObsidianSurface,
                    border = BorderStroke(1.2.dp, CloudCyan.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("encrypt_choice_keep_originals_button")
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            tint = CloudCyan,
                            modifier = Modifier.size(22.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.vault_encrypt_keep_originals_btn),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = CloudCyan
                            )
                            Text(
                                text = stringResource(R.string.vault_encrypt_keep_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = CloudCyan
                        )
                    }
                }

                // Option 2: Encrypt & Delete Originals
                Surface(
                    onClick = onDeleteOriginals,
                    shape = RoundedCornerShape(14.dp),
                    color = ObsidianSurface,
                    border = BorderStroke(1.2.dp, ReelCoral.copy(alpha = 0.75f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("encrypt_choice_delete_originals_button")
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = null,
                            tint = ReelCoral,
                            modifier = Modifier.size(22.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.vault_encrypt_delete_originals_btn),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = ReelCoral
                            )
                            Text(
                                text = stringResource(R.string.vault_encrypt_delete_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = ReelCoral
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("encrypt_choice_cancel_button")
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

/**
 * Explicit destination chooser shown when decrypting 1 or more vault files:
 * lets the user pick between restoring to the original source location ("Ana / Orijinal Alan")
 * or choosing any desired path on Device Storage or USB ("İstenen Yol").
 */
@Composable
fun DecryptVaultDestinationDialog(
    entries: List<VaultEntryRecord>,
    initialRemoveFromVault: Boolean,
    onDecryptToOriginal: (removeFromVault: Boolean) -> Unit,
    onDecryptToChosenPath: (removeFromVault: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var removeFromVault by rememberSaveable { mutableStateOf(initialRemoveFromVault) }
    val singleOriginalPath = entries.singleOrNull()?.originalParentPath?.takeIf { it.isNotBlank() }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianSurfaceElevated,
        icon = { Icon(Icons.Rounded.LockOpen, contentDescription = null, tint = CinemaAmber) },
        title = { Text(stringResource(R.string.vault_decrypt_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.vault_decrypt_dialog_desc, entries.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Option 1: Restore to Original / Main Location
                Surface(
                    onClick = { onDecryptToOriginal(removeFromVault) },
                    shape = RoundedCornerShape(14.dp),
                    color = ObsidianSurface,
                    border = BorderStroke(1.2.dp, CinemaAmber.copy(alpha = 0.75f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("decrypt_dialog_original_button")
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Restore,
                            contentDescription = null,
                            tint = CinemaAmber,
                            modifier = Modifier.size(22.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.vault_decrypt_to_original),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = CinemaAmber
                            )
                            Text(
                                text = if (singleOriginalPath != null) {
                                    stringResource(R.string.vault_decrypt_original_desc_single, singleOriginalPath)
                                } else {
                                    stringResource(R.string.vault_decrypt_original_desc_multi)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = CinemaAmber
                        )
                    }
                }

                // Option 2: Choose Custom Target Path (Internal Storage or USB)
                Surface(
                    onClick = { onDecryptToChosenPath(removeFromVault) },
                    shape = RoundedCornerShape(14.dp),
                    color = ObsidianSurface,
                    border = BorderStroke(1.2.dp, CloudCyan.copy(alpha = 0.75f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("decrypt_dialog_custom_path_button")
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DriveFileMove,
                            contentDescription = null,
                            tint = CloudCyan,
                            modifier = Modifier.size(22.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.vault_decrypt_to_chosen_folder),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = CloudCyan
                            )
                            Text(
                                text = stringResource(R.string.vault_decrypt_chosen_desc),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = CloudCyan
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { removeFromVault = !removeFromVault }
                        .testTag("decrypt_dialog_remove_checkbox")
                ) {
                    Checkbox(
                        checked = removeFromVault,
                        onCheckedChange = { removeFromVault = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = CinemaAmber,
                            checkmarkColor = ObsidianBase
                        )
                    )
                    Text(
                        text = stringResource(R.string.vault_remove_after_decrypt),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
fun UnlockVaultPasswordDialog(
    state: VaultUnlockPromptState,
    onDismiss: () -> Unit,
    onSubmitPassword: (password: String, rememberPassword: Boolean) -> Unit,
    onUnlockWithSavedPassword: () -> Unit,
    onForgetSavedPassword: () -> Unit
) {
    val context = LocalContext.current
    val fragmentActivity = remember(context) { context.findVaultHostFragmentActivity() }
    val canUseBiometric = state.biometricAvailable && fragmentActivity != null

    var password by remember { mutableStateOf("") }
    var rememberPassword by rememberSaveable { mutableStateOf(true) }
    var showPassword by remember { mutableStateOf(false) }
    var biometricError by remember { mutableStateOf<String?>(null) }

    fun launchBiometricPrompt() {
        val act = fragmentActivity ?: return
        if (!state.hasSavedPassword || state.isUnlocking) return
        biometricError = null
        BiometricAuthHelper.authenticate(
            activity = act,
            title = context.getString(R.string.biometric_vault_title),
            subtitle = "${state.location.name} • ${state.location.storageLabel}",
            onSuccess = { onUnlockWithSavedPassword() },
            onCancelledOrError = { err ->
                if (!err.isNullOrBlank()) {
                    biometricError = err
                }
            }
        )
    }

    // Auto-launch biometric prompt once when a remembered password exists for this vault
    LaunchedEffect(state.vaultKey, state.hasSavedPassword, canUseBiometric) {
        if (state.hasSavedPassword && canUseBiometric && !state.isUnlocking && state.errorMessage == null) {
            launchBiometricPrompt()
        }
    }

    AlertDialog(
        onDismissRequest = { if (!state.isUnlocking) onDismiss() },
        containerColor = ObsidianSurfaceElevated,
        icon = { Icon(Icons.Rounded.Lock, contentDescription = null, tint = CinemaAmber) },
        title = { Text(state.location.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (state.pendingItemsToEncrypt.isNotEmpty()) {
                        stringResource(
                            if (state.pendingDeleteOriginals) {
                                R.string.vault_unlock_for_move_delete_desc
                            } else {
                                R.string.vault_unlock_for_move_keep_desc
                            },
                            state.pendingItemsToEncrypt.size,
                            state.location.storageLabel
                        )
                    } else {
                        stringResource(R.string.vault_unlock_desc, state.location.storageLabel)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (state.hasSavedPassword) {
                    Button(
                        onClick = {
                            if (canUseBiometric) {
                                launchBiometricPrompt()
                            } else {
                                onUnlockWithSavedPassword()
                            }
                        },
                        enabled = !state.isUnlocking,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CloudCyan,
                            contentColor = ObsidianBase
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("unlock_vault_biometric_button")
                    ) {
                        Icon(
                            imageVector = if (canUseBiometric) Icons.Rounded.Fingerprint else Icons.Rounded.Key,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                if (canUseBiometric) R.string.biometric_unlock_button
                                else R.string.vault_unlock_with_saved_password
                            ),
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = onForgetSavedPassword,
                            enabled = !state.isUnlocking,
                            modifier = Modifier.testTag("forget_vault_saved_password_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.KeyOff,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.vault_forget_saved_password),
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        biometricError = null
                    },
                    label = { Text(stringResource(R.string.vault_password_label)) },
                    singleLine = true,
                    enabled = !state.isUnlocking,
                    isError = !state.errorMessage.isNullOrBlank() || !biometricError.isNullOrBlank(),
                    supportingText = (state.errorMessage ?: biometricError)?.let { err -> { Text(err) } },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "Şifreyi göster/gizle"
                            )
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("unlock_vault_password_input")
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = !state.isUnlocking) { rememberPassword = !rememberPassword }
                        .testTag("unlock_vault_remember_checkbox")
                ) {
                    Checkbox(
                        checked = rememberPassword,
                        onCheckedChange = { if (!state.isUnlocking) rememberPassword = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = CinemaAmber,
                            checkmarkColor = ObsidianBase
                        )
                    )
                    Text(
                        text = stringResource(R.string.vault_remember_password_label),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                if (state.isUnlocking) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = CinemaAmber
                        )
                        Text(
                            text = stringResource(R.string.vault_unlocking_progress),
                            style = MaterialTheme.typography.labelSmall,
                            color = CinemaAmber
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmitPassword(password, rememberPassword) },
                enabled = password.isNotEmpty() && !state.isUnlocking,
                colors = ButtonDefaults.buttonColors(
                    containerColor = CinemaAmber,
                    contentColor = ObsidianBase
                ),
                modifier = Modifier.testTag("unlock_vault_confirm_button")
            ) {
                Text(stringResource(R.string.sources_direct_usb_unlock_action), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !state.isUnlocking) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
fun MoveToVaultPickerDialog(
    state: MoveToVaultPickerState,
    storageTargets: List<VaultStorageTarget>,
    onSelectVault: (VaultLocation) -> Unit,
    onCreateNewVaultAndMove: (name: String, password: String, rememberPassword: Boolean, target: VaultStorageTarget?) -> Unit,
    onDismiss: () -> Unit
) {
    var showCreateNewVault by remember { mutableStateOf(false) }

    if (showCreateNewVault) {
        CreateEncryptedFolderDialog(
            storageTargets = storageTargets,
            onDismiss = { showCreateNewVault = false },
            onConfirm = { name, pass, rememberPw, target ->
                showCreateNewVault = false
                onCreateNewVaultAndMove(name, pass, rememberPw, target)
            }
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianSurfaceElevated,
        icon = { Icon(Icons.Rounded.EnhancedEncryption, contentDescription = null, tint = CinemaAmber) },
        title = { Text(stringResource(R.string.vault_move_picker_title)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.vault_move_picker_desc, state.itemsToEncrypt.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (state.isLoading) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = CinemaAmber, modifier = Modifier.size(26.dp))
                    }
                } else if (state.discoveredVaults.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = ObsidianSurface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.vault_move_no_existing_vaults),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 240.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(state.discoveredVaults, key = { it.folderPathOrUri }) { vault ->
                            Surface(
                                onClick = { onSelectVault(vault) },
                                shape = RoundedCornerShape(12.dp),
                                color = ObsidianSurface,
                                border = BorderStroke(1.dp, CinemaAmber.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("pick_vault_${vault.id}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.EnhancedEncryption,
                                        contentDescription = null,
                                        tint = CinemaAmber,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = vault.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = vault.storageLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Rounded.FolderOpen,
                                        contentDescription = null,
                                        tint = CloudCyan,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                if (storageTargets.isNotEmpty()) {
                    OutlinedButton(
                        onClick = { showCreateNewVault = true },
                        border = BorderStroke(1.dp, CinemaAmber),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("move_to_vault_create_new_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CreateNewFolder,
                            contentDescription = null,
                            tint = CinemaAmber,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.vault_create_new_and_move),
                            color = CinemaAmber,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

private tailrec fun Context?.findVaultHostFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findVaultHostFragmentActivity()
    else -> null
}
