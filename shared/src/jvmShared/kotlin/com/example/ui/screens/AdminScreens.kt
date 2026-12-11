package com.example.ui.screens

import com.example.ui.components.LocalSarimFeedback
import com.example.util.FeedbackTone
import com.example.util.FeedbackKind
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.backup.CloseYearModule
import com.example.data.backup.CloseYearResult
import com.example.data.backup.CloseYearSummary
import com.example.viewmodel.CloseYearLiveRow
import com.example.data.local.AppAccountEntity
import com.example.data.local.JsonCodecs
import com.example.data.model.RolesHelper
import com.example.data.model.UserRole
import com.example.data.repository.SarimLinkEngine
import com.example.data.repository.SarimSeedHelper
import com.example.ui.components.*
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.util.AppDialogRequest
import com.example.util.DialogTone
import com.example.util.SarimFormat
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun AppAccountsScreen(
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  var email by remember { mutableStateOf("") }
  var password by remember { mutableStateOf("") }
  var showPassword by remember { mutableStateOf(false) }
  var fullName by remember { mutableStateOf("") }
  var selectedRoles by remember { mutableStateOf(setOf(UserRole.REP)) }
  var passwordTarget by remember { mutableStateOf<AppAccountEntity?>(null) }

  LaunchedEffect(state.currentUid, state.isOnline) {
    viewModel.refreshAccounts()
  }

  val wsRootUid = remember(state.workspaceOwnerUid, state.currentUid) {
    state.workspaceOwnerUid?.takeIf { it.isNotBlank() } ?: state.currentUid
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    SarimEntryComposerCard(
      badge = "NEW ACCOUNT",
      title = "Add Account",
      subtitle = "Invite team member & combine role permissions",
      accent = palette.green,
      icon = SolarIcons.PersonAdd,
      footer = {
        SarimPrimaryButton(
          text = if (state.isAccountActionBusy) "Working..." else "Add Account",
          icon = SolarIcons.PersonAdd,
          enabled = !state.isAccountActionBusy,
          testTag = "acct_add_btn",
          onClick = {
            val eClean = email.trim()
            if (!eClean.contains("@") || !eClean.contains(".")) {
              viewModel.showDialog(AppDialogRequest("Invalid Email", "Enter a valid email address.", tone = DialogTone.ERROR, cancelLabel = null))
              return@SarimPrimaryButton
            }
            if (password.length < 8) {
              viewModel.showDialog(AppDialogRequest("Weak Password", "Password must be at least 8 characters.", tone = DialogTone.ERROR, cancelLabel = null))
              return@SarimPrimaryButton
            }
            if (fullName.trim().isEmpty()) {
              viewModel.showDialog(AppDialogRequest("Name Required", "Enter the person's full name.", tone = DialogTone.ERROR, cancelLabel = null))
              return@SarimPrimaryButton
            }
            viewModel.submitNewAccount(
              email = eClean,
              password = password,
              name = fullName.trim(),
              roles = selectedRoles,
              onClearForm = {
                email = ""
                password = ""
                fullName = ""
              },
            )
          },
        )
      },
    ) {
      SarimContextWell(label = "Credentials", accent = palette.green) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalAlignment = Alignment.Top,
        ) {
          SarimTextField(
            value = email,
            onValueChange = { email = it },
            label = "Email",
            placeholder = "user@example.com",
            keyboardType = KeyboardType.Email,
            modifier = Modifier.weight(1f),
            testTag = "acct_new_email",
          )
          SarimTextField(
            value = fullName,
            onValueChange = { fullName = it },
            label = "Name",
            maxLength = 80,
            placeholder = "full name",
            modifier = Modifier.weight(1f),
            testTag = "acct_new_name",
          )
        }
        SarimTextField(
          value = password,
          onValueChange = { password = it },
          label = "Password",
          placeholder = "min 8 characters",
          isPassword = true,
          passwordVisible = showPassword,
          trailingContent = {
            IconButton(
              onClick = { showPassword = !showPassword },
              modifier = Modifier.minimumInteractiveComponentSize().testTag("acct_toggle_pwd_btn"),
            ) {
              Icon(if (showPassword) SolarIcons.VisibilityOff else SolarIcons.Visibility, contentDescription = "Toggle password", tint = palette.textMuted)
            }
          },
          testTag = "acct_new_password",
        )
      }

      SarimContextWell(label = "Roles (Combinable)", accent = palette.cyan) {
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          UserRole.entries.forEach { role ->
            val active = role in selectedRoles
            FilterChip(
              selected = active,
              onClick = {
                selectedRoles = if (active && selectedRoles.size > 1) selectedRoles - role else selectedRoles + role
              },
              label = { Text(role.label) },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("acct_role_${role.name.lowercase()}"),
            )
          }
        }
      }
    }

    SarimCard {
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        SarimSectionHeader(
          title = "Registered Accounts",
          icon = SolarIcons.ManageAccounts,
          accent = palette.cyan,
          badge = "${state.accounts.size}",
          modifier = Modifier.weight(1f),
        )
        SarimSecondaryButton(
          text = "Refresh",
          icon = SolarIcons.Refresh,
          testTag = "acct_refresh_btn",
          onClick = { viewModel.refreshAccounts() },
        )
      }

      if (state.accounts.isEmpty()) {
        Text("No accounts configured. Add an account above to assign role permissions.", color = palette.textMuted, fontSize = 12.5.sp)
      } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          state.accounts.forEach { acct ->
            val targetUid = acct.uid.ifBlank { acct.id }
            val isOwner = targetUid == wsRootUid
            val isSelf = targetUid == state.currentUid
            val acctRoles = RolesHelper.parseRolesCsv(acct.rolesCsv)
            Surface(
              modifier = Modifier.fillMaxWidth(),
              shape = RoundedCornerShape(16.dp),
              color = MaterialTheme.colorScheme.surfaceContainerLow,
              border = BorderStroke(1.dp, palette.border.copy(alpha = 0.75f)),
            ) {
              Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                      Text(acct.name.ifBlank { acct.email }, color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.5.sp)
                      if (isOwner) SarimChip("Owner", palette.green)
                      if (isSelf) SarimChip("You", palette.cyan)
                      if (!acct.approved) SarimChip("Suspended", palette.red)
                    }
                    Text(acct.email, color = palette.textMuted, fontSize = 12.sp)
                    Text(
                      text = "Roles: ${RolesHelper.roleNames(acctRoles)}",
                      color = palette.cyan,
                      fontSize = 11.5.sp,
                      fontWeight = FontWeight.Medium,
                    )
                  }
                  IconButton(
                    enabled = !state.isAccountActionBusy,
                    onClick = { passwordTarget = acct },
                    modifier = Modifier
                      .minimumInteractiveComponentSize()
                      .testTag("acct_pwd_$targetUid"),
                  ) {
                    Icon(
                      imageVector = SolarIcons.VpnKey,
                      contentDescription = "Update password",
                      tint = palette.cyan,
                    )
                  }
                  if (!isOwner && !isSelf) {
                    IconButton(
                      enabled = !state.isAccountActionBusy,
                      onClick = { viewModel.toggleAccountSuspension(acct) },
                      modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("acct_suspend_$targetUid"),
                    ) {
                      Icon(
                        imageVector = if (acct.approved) SolarIcons.Block else SolarIcons.CheckCircle,
                        contentDescription = if (acct.approved) "Suspend account" else "Reinstate account",
                        tint = if (acct.approved) palette.amber else palette.green,
                      )
                    }
                    IconButton(
                      enabled = !state.isAccountActionBusy,
                      onClick = { viewModel.removeAccount(acct) },
                      modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("acct_remove_$targetUid"),
                    ) {
                      Icon(SolarIcons.Delete, contentDescription = "Remove account", tint = palette.red)
                    }
                  }
                }

                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                  verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  RolesHelper.ROLE_KEYS.forEach { roleKey ->
                    val active = roleKey in acctRoles
                    FilterChip(
                      selected = active,
                      enabled = !state.isAccountActionBusy,
                      onClick = { viewModel.toggleAccountRole(acct, roleKey) },
                      label = { Text(RolesHelper.ROLE_LABELS[roleKey] ?: roleKey, fontSize = 11.5.sp) },
                      modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("acct_chip_${targetUid}_$roleKey"),
                    )
                  }
                }
              }
            }
          }
        }
      }
    }
    Spacer(Modifier.height(24.dp))
  }

  passwordTarget?.let { targetAcct ->
    val targetUid = targetAcct.uid.ifBlank { targetAcct.id }
    val isSelfTarget = targetUid == state.currentUid
    RegisteredAccountPasswordDialog(
      account = targetAcct,
      isSelf = isSelfTarget,
      isBusy = state.isAccountActionBusy,
      onDismiss = { if (!state.isAccountActionBusy) passwordTarget = null },
      onSubmitUpdate = { currentPwd, newPwd, onInlineError ->
        SarimPlatformUiHooks.updateAccountPassword(
          viewModel,
          targetAcct,
          currentPwd,
          newPwd,
          { passwordTarget = null },
          onInlineError,
        )
      },
      onSendResetEmail = {
        viewModel.sendAccountPasswordReset(
          acct = targetAcct,
          onDismissDialog = { passwordTarget = null },
        )
      },
    )
  }
}

@Composable
private fun RegisteredAccountPasswordDialog(
  account: AppAccountEntity,
  isSelf: Boolean,
  isBusy: Boolean,
  onDismiss: () -> Unit,
  onSubmitUpdate: (currentPassword: String, newPassword: String, onInlineError: (String) -> Unit) -> Unit,
  onSendResetEmail: () -> Unit,
) {
  val palette = LocalSarimPalette.current
  var currentPassword by remember(account.uid, account.id) { mutableStateOf("") }
  var newPassword by remember(account.uid, account.id) { mutableStateOf("") }
  var confirmPassword by remember(account.uid, account.id) { mutableStateOf("") }
  var showCurrent by remember { mutableStateOf(false) }
  var showNew by remember { mutableStateOf(false) }
  var inlineError by remember(account.uid, account.id) { mutableStateOf("") }

  SarimGlassDialogShell(
    tone = DialogTone.CONFIRM,
    icon = SolarIcons.VpnKey,
    title = "Update Login Password",
    chipLabel = "Account",
    subtitle = "${account.name.ifBlank { account.email }} • ${account.email}",
    dismissOnClickOutside = !isBusy,
    maxWidth = 440.dp,
    onDismiss = onDismiss,
    footerContent = {
      SarimSecondaryButton(
        text = "Send Reset Email",
        icon = SolarIcons.Email,
        modifier = Modifier.fillMaxWidth(),
        testTag = "acct_pwd_reset_email_btn",
        onClick = {
          if (!isBusy) onSendResetEmail()
        },
      )
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SarimGlassDialogButton(
          text = "Cancel",
          solid = false,
          tone = DialogTone.CONFIRM,
          enabled = !isBusy,
          onClick = onDismiss,
          modifier = Modifier.weight(1f),
          testTag = "acct_pwd_cancel_btn",
        )
        SarimGlassDialogButton(
          text = if (isBusy) "Updating..." else "Update Password",
          solid = true,
          tone = DialogTone.CONFIRM,
          enabled = !isBusy,
          onClick = {
            inlineError = ""
            if (newPassword.length < 6) {
              inlineError = "New password must be at least 6 characters."
              return@SarimGlassDialogButton
            }
            if (newPassword != confirmPassword) {
              inlineError = "New password and confirmation do not match."
              return@SarimGlassDialogButton
            }
            onSubmitUpdate(currentPassword, newPassword) { err ->
              inlineError = err
            }
          },
          modifier = Modifier.weight(3f),
          testTag = "acct_pwd_submit_btn",
        )
      }
    },
  ) {
    Text(
      text = if (isSelf) {
        "Set or update the login password for your account. Email & Password and Google Sign-In automatically open the exact same account."
      } else {
        "Enter the account's current password to set a new password immediately, or tap Send Reset Email if the user signs in with Google or forgot their password."
      },
      color = palette.textMuted,
      fontSize = 12.5.sp,
      lineHeight = 18.sp,
    )

    SarimTextField(
      value = currentPassword,
      onValueChange = { currentPassword = it; inlineError = "" },
      label = if (isSelf) "Current Password (optional)" else "Current Password (for direct update)",
      placeholder = if (isSelf) "Leave blank unless prompted" else "Current password or leave blank to reset",
      isPassword = true,
      passwordVisible = showCurrent,
      keyboardType = KeyboardType.Password,
      trailingContent = {
        IconButton(
          onClick = { showCurrent = !showCurrent },
          modifier = Modifier.minimumInteractiveComponentSize().testTag("acct_pwd_toggle_current"),
        ) {
          Icon(
            imageVector = if (showCurrent) SolarIcons.VisibilityOff else SolarIcons.Visibility,
            contentDescription = if (showCurrent) "Hide current password" else "Show current password",
            tint = palette.textMuted,
          )
        }
      },
      testTag = "acct_pwd_current_input",
    )

    SarimTextField(
      value = newPassword,
      onValueChange = { newPassword = it; inlineError = "" },
      label = "New Password",
      placeholder = "Minimum 6 characters",
      isPassword = true,
      passwordVisible = showNew,
      keyboardType = KeyboardType.Password,
      trailingContent = {
        IconButton(
          onClick = { showNew = !showNew },
          modifier = Modifier.minimumInteractiveComponentSize().testTag("acct_pwd_toggle_new"),
        ) {
          Icon(
            imageVector = if (showNew) SolarIcons.VisibilityOff else SolarIcons.Visibility,
            contentDescription = if (showNew) "Hide new password" else "Show new password",
            tint = palette.textMuted,
          )
        }
      },
      testTag = "acct_pwd_new_input",
    )

    SarimTextField(
      value = confirmPassword,
      onValueChange = { confirmPassword = it; inlineError = "" },
      label = "Confirm New Password",
      placeholder = "Re-enter new password",
      isPassword = true,
      passwordVisible = showNew,
      keyboardType = KeyboardType.Password,
      testTag = "acct_pwd_confirm_input",
    )

    if (inlineError.isNotBlank()) {
      SarimCallout(text = inlineError, toneColor = palette.red)
    }
  }
}

@Composable
fun StoreManagerScreen(
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val scope = rememberCoroutineScope()
  val scrollState = rememberScrollState()
  val stores = remember(state.stores) { state.stores.filter { !it.isDeleted } }
  val formulas = remember(state.formulas) { state.formulas.filter { !it.isDeleted } }
  val formulaOptions = remember(formulas) {
    val countsByName = formulas.groupingBy { it.name.trim().uppercase() }.eachCount()
    val decodedCounts = formulas.associate { it.id to JsonCodecs.decodeIngredients(it.ingredientsJson).size }
    listOf("" to "Select formula") + formulas.map { f ->
      val ingCount = decodedCounts[f.id] ?: 0
      val isDup = (countsByName[f.name.trim().uppercase()] ?: 0) > 1
      val label = when {
        ingCount == 0 -> "${f.name} (No materials)"
        isDup -> "${f.name} ($ingCount materials · #${f.id.takeLast(4)})"
        else -> f.name
      }
      f.id to label
    }
  }

  var editingStoreKey by remember { mutableStateOf<String?>(null) }
  var storeName by remember { mutableStateOf("") }
  var selectedFormulaId by remember { mutableStateOf("") }
  var salePriceText by remember { mutableStateOf("") }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(scrollState)
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    SarimEntryComposerCard(
      badge = if (editingStoreKey == null) "NEW STORE" else "EDIT STORE",
      title = if (editingStoreKey == null) "New Store" else storeName.uppercase(),
      subtitle = "Store identity, linked formula & base rate",
      accent = palette.green,
      icon = SolarIcons.Storefront,
      isEditing = editingStoreKey != null,
      modifier = Modifier.testTag("store_form_heading"),
      footer = {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          if (editingStoreKey != null) {
            val origStore = stores.firstOrNull { it.storeKey == editingStoreKey }
            val currentPrice = if (salePriceText.isBlank()) (origStore?.salePricePerKg ?: 0.0) else (SarimFormat.parseSafeDouble(salePriceText) ?: 0.0)
            val hasEdits = origStore == null ||
              selectedFormulaId != origStore.formulaId ||
              kotlin.math.abs(currentPrice - origStore.salePricePerKg) > 1e-6
            SarimSecondaryButton(
              text = "Cancel",
              icon = SolarIcons.Close,
              modifier = Modifier.weight(1f),
              onClick = {
                viewModel.requestCancelEdit(hasEdits) {
                  editingStoreKey = null; storeName = ""; selectedFormulaId = ""; salePriceText = ""
                }
              },
            )
          }
          SarimPrimaryButton(
            text = if (editingStoreKey == null) "Add Store" else "Update",
            icon = if (editingStoreKey == null) SolarIcons.AddBusiness else SolarIcons.Save,
            modifier = Modifier.weight(1f),
            onClick = {
              val clean = storeName.trim()
              if (clean.isEmpty()) {
                viewModel.showDialog(AppDialogRequest("Name Required", "Enter a store name.", tone = DialogTone.ERROR, cancelLabel = null))
                return@SarimPrimaryButton
              }
              val chosenFormula = formulas.firstOrNull { it.id == selectedFormulaId }
              if (chosenFormula == null) {
                viewModel.showDialog(AppDialogRequest("Formula Required", "Choose a formula for this store.", tone = DialogTone.ERROR, cancelLabel = null))
                return@SarimPrimaryButton
              }
              if (clean.length > 80) {
                viewModel.showDialog(AppDialogRequest("Invalid Name", "Store name is too long (at most 80 characters).", tone = DialogTone.ERROR, cancelLabel = null))
                return@SarimPrimaryButton
              }
              val priceBlank = salePriceText.isBlank()
              val typedPrice = SarimFormat.parseSafeDouble(salePriceText)
              val price: Double? = if (priceBlank) null else typedPrice
              if (!priceBlank && (typedPrice == null || typedPrice < 0.01 || typedPrice > 100_000_000.0)) {
                val msg = when {
                  typedPrice == null -> "Sale price must be a plain number such as 12.5."
                  typedPrice < 0.01 -> "Sale price cannot be less than 0.01."
                  else -> "Sale price cannot be more than 100,000,000."
                }
                viewModel.showDialog(AppDialogRequest("Invalid Price", msg, tone = DialogTone.ERROR, cancelLabel = null))
                return@SarimPrimaryButton
              }
              val dupStore = stores.any { it.storeKey != editingStoreKey && it.name.equals(clean, ignoreCase = true) }
              if (dupStore) {
                viewModel.showDialog(AppDialogRequest("Duplicate Store", "A store named \"$clean\" already exists.", tone = DialogTone.WARNING, cancelLabel = null))
                return@SarimPrimaryButton
              }
              val isEditing = editingStoreKey != null
              viewModel.showDialog(
                AppDialogRequest(
                  title = if (isEditing) "Update Store?" else "Save Store?",
                  body = "${if (isEditing) "Update" else "Add"} store \"$clean\"?\nFormula: ${chosenFormula.name}\nSale Price: ${if (price != null) SarimFormat.formatRs(price) else "unchanged"}/kg",
                  tone = if (isEditing) DialogTone.WARNING else DialogTone.CONFIRM,
                  confirmLabel = if (isEditing) "Update" else "Save",
                  onConfirm = {
                    viewModel.launchSafely(
                      errorTitle = "Save Store Failed",
                      successMessage = "Store saved",
                      onSuccess = {
                        editingStoreKey = null
                        storeName = ""
                        selectedFormulaId = ""
                        salePriceText = ""
                      },
                    ) {
                      viewModel.repository.saveStore(clean, chosenFormula.id, price, editingStoreKey)
                    }
                  },
                )
              )
            },
          )
        }
        Text(
          "A store's key is generated from its name when created (ZUBAIR becomes zubair) and stays locked.",
          color = palette.textMuted,
          fontSize = 11.5.sp,
        )
      },
    ) {
      SarimContextWell(label = "Store & Formula", accent = palette.green) {
        SarimTextField(
          value = storeName,
          onValueChange = { storeName = it },
          label = "Store Name",
          placeholder = "e.g. KARACHI",
          maxLength = 32,
          readOnly = editingStoreKey != null,
          testTag = "store_name_input",
        )
        if (editingStoreKey == null && storeName.isNotBlank()) {
          Text(
            "Generated key: ${SarimSeedHelper.storeKeyFromName(storeName)}",
            color = palette.textMuted,
            fontSize = 11.5.sp,
          )
        }
        val selectedFormula = formulas.firstOrNull { it.id == selectedFormulaId }
        val selectedFormulaLabel = formulaOptions.firstOrNull { it.first == selectedFormulaId }?.second ?: "Select formula"
        SarimPopoverSelector(
          label = "Formula",
          selectedText = selectedFormulaLabel,
          options = formulaOptions.map { it.second },
          onSelect = { idx, _ -> selectedFormulaId = formulaOptions.getOrNull(idx)?.first.orEmpty() },
          testTag = "store_formula_btn",
        )
        if (selectedFormula != null && JsonCodecs.decodeIngredients(selectedFormula.ingredientsJson).isEmpty()) {
          SarimCallout(
            text = "Selected formula \"${selectedFormula.name}\" has no materials configured yet. Configure materials in Formula Store before producing.",
            toneColor = palette.amber,
          )
        }
        SarimTextField(
          value = salePriceText,
          onValueChange = { salePriceText = it },
          label = "Sale Price (per kg)",
          placeholder = "0.00",
          prefixText = "Rs",
          keyboardType = KeyboardType.Decimal,
          testTag = "store_sale_price_input",
        )
      }
    }

    SarimCard {
      SarimSectionHeader(
        title = "Existing Stores",
        icon = SolarIcons.Store,
        accent = palette.cyan,
        badge = "${stores.size}",
      )
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        stores.forEach { st ->
          val linkedFormula = formulas.firstOrNull { it.id == st.formulaId }
          val formulaHasMaterials = linkedFormula != null && JsonCodecs.decodeIngredients(linkedFormula.ingredientsJson).isNotEmpty()
          val formulaStatus = when {
            linkedFormula == null -> "Unlinked"
            !formulaHasMaterials -> "${linkedFormula.name} (No materials)"
            else -> linkedFormula.name
          }
          Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(15.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, palette.border.copy(alpha = 0.75f)),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                val hasRecords = SarimLinkEngine.storeUsage(
                  storeKey = st.storeKey, production = state.productionEntries, factoryBatches = state.factoryBatches,
                  sales = state.sales, returns = state.returnLogs, stockTransfers = state.stockTransfers, settlements = state.settlements,
                ).totalCount > 0
                Text(st.name, color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(
                  "Key: ${st.storeKey} · $formulaStatus" + if (hasRecords) " · Has records" else "",
                  color = if (linkedFormula == null || !formulaHasMaterials) palette.amber else palette.textMuted,
                  fontSize = 12.sp,
                )
                Text("Sale Price: ${if (st.salePricePerKg > 0.0) SarimFormat.formatQty(st.salePricePerKg, 2) else "0"}/kg", color = palette.textMuted, fontSize = 12.sp)
              }
              val isDefaultStore = com.example.util.DefaultStore.resolve(stores, state.defaultStoreKey)?.storeKey == st.storeKey
              Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("DEFAULT", color = if (isDefaultStore) palette.green else palette.textMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                val feedback = LocalSarimFeedback.current
                Switch(
                  checked = isDefaultStore,
                  modifier = Modifier.scale(0.75f).testTag("store_default_switch_${st.storeKey}"),
                  onCheckedChange = { on ->
                    if (on && !isDefaultStore) {
                      feedback(FeedbackKind.TOGGLE_ON, FeedbackTone.PRIMARY)
                      viewModel.launchSafely(errorTitle = "Set Default Store Failed", successMessage = "${st.name} is now the default store") {
                        viewModel.repository.setDefaultStore(st.storeKey)
                      }
                    }
                  },
                )
              }
              IconButton(
                modifier = Modifier.minimumInteractiveComponentSize(),
                onClick = {
                  editingStoreKey = st.storeKey
                  storeName = st.name
                  selectedFormulaId = formulas.firstOrNull { it.id == st.formulaId }?.id.orEmpty()
                  salePriceText = if (st.salePricePerKg <= 0.0) "" else if (st.salePricePerKg % 1.0 == 0.0) st.salePricePerKg.toLong().toString() else st.salePricePerKg.toString()
                  scope.launch { scrollState.animateScrollTo(0) }
                },
              ) {
                Icon(SolarIcons.Edit, contentDescription = "Edit store", tint = palette.cyan)
              }
              if (!SarimSeedHelper.isBuiltinStoreKey(st.storeKey)) IconButton(
                modifier = Modifier.minimumInteractiveComponentSize(),
                onClick = {
                  val blockMsg = SarimLinkEngine.storeUsage(
                    storeKey = st.storeKey,
                    production = state.productionEntries,
                    factoryBatches = state.factoryBatches,
                    sales = state.sales,
                    returns = state.returnLogs,
                    stockTransfers = state.stockTransfers,
                    settlements = state.settlements,
                  ).blockMessage(st.name)
                  if (blockMsg != null) {
                    viewModel.showDialog(AppDialogRequest("Cannot Delete Store", blockMsg, tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                  } else {
                    viewModel.showDialog(
                      AppDialogRequest(
                        title = "Delete Store",
                        body = "Delete store ${st.name}? It will no longer appear in Production or Sales.",
                        tone = DialogTone.PERMANENT,
                        confirmLabel = "Delete",
                        onConfirm = {
                          viewModel.launchSafely(errorTitle = "Delete Store Failed", successMessage = "Deleted store ${st.name}") {
                            viewModel.repository.deleteStore(st.storeKey)
                          }
                        },
                      )
                    )
                  }
                },
              ) {
                Icon(SolarIcons.Delete, contentDescription = "Delete store", tint = palette.red)
              }
            }
          }
        }
      }
    }
    Spacer(Modifier.height(24.dp))
  }
}

@Composable
fun CloseFinancialYearScreen(
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val cy by viewModel.closeYear.collectAsState()
  var password by remember { mutableStateOf("") }
  var showPassword by remember { mutableStateOf(false) }
  var summary by remember { mutableStateOf<CloseYearSummary?>(null) }
  var summaryFailed by remember { mutableStateOf(false) }

  // The close keeps running in the ViewModel; do not let Back drop out of the screen halfway through it.
  SarimPlatformUiHooks.platformBackHandler(cy.running) { }

  LaunchedEffect(cy.result, cy.running) {
    if (cy.result == null && !cy.running) {
      summaryFailed = false
      summary = runCatching { viewModel.previewCloseYear() }.onFailure { summaryFailed = true }.getOrNull()
    }
  }

  val saveCopy = SarimPlatformUiHooks.rememberBackupSaver(
    false,
    { where ->
      viewModel.showDialog(AppDialogRequest("Backup Saved", "A copy of the year-end backup was saved to $where.", tone = DialogTone.SUCCESS, confirmLabel = "OK", cancelLabel = null))
    },
    { msg ->
      viewModel.showDialog(AppDialogRequest("Save Failed", msg, tone = DialogTone.ERROR, confirmLabel = "OK", cancelLabel = null))
    },
  )

  val result = cy.result
  val isComplete = result != null
  val accent = if (isComplete) palette.green else palette.red

  fun startClose() {
    viewModel.showDialog(
      AppDialogRequest(
        title = "Close Financial Year?",
        body = "This will verify your password, save an encrypted backup, merge historical transactions into opening balances, and broadcast the year close to all devices.\nDeleted-records history is cleared. Only the backup can reverse this.",
        tone = DialogTone.PERMANENT,
        confirmLabel = "Close Year",
        onConfirm = {
          val pwd = password
          password = ""
          viewModel.startCloseFinancialYear(pwd) { name, bytes -> SarimPlatformUiHooks.persistYearCloseBackup(name, bytes) }
        },
      )
    )
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    SarimCard(tonalAccent = accent) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SarimTonalIconBadge(
          icon = if (isComplete) SolarIcons.CheckCircle else SolarIcons.EventRepeat,
          accent = accent,
          size = 42.dp,
          iconSize = 22.dp,
          cornerRadius = 12.dp,
        )
        Column(modifier = Modifier.weight(1f)) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (isComplete) "FINANCIAL YEAR CLOSED" else "CLOSE FINANCIAL YEAR", color = accent, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            SarimChip(if (isComplete) "DONE" else if (cy.running) "PROCESSING" else "PREVIEW", if (cy.running) palette.amber else accent)
          }
          Text(
            when {
              isComplete -> "${cy.closedDate} · Year #${cy.closeCount}"
              cy.running -> "Processing in progress…"
              else -> "Merge all records into opening balances"
            },
            color = palette.textMuted,
            fontSize = 12.5.sp,
          )
        }
      }
    }

    if (!isComplete) {
      SarimCard {
        SarimFieldLabel("Compaction Preview")
        val modules = summary?.modules
        when {
          modules != null -> modules.forEach { m -> CloseYearModuleRow(m, compacted = null) }
          summaryFailed -> Text("Could not load the preview. You can still close the year.", color = palette.amber, fontSize = 12.sp)
          else -> Text("Reading records…", color = palette.textMuted, fontSize = 12.sp)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
        PreviewRow("Daily Ledger Entries", "${state.dailyLedger.count { !it.isDeleted }} entries")
        PreviewRow("Customer Debt Rolled Forward", SarimFormat.formatRs(state.customers.filter { !it.isDeleted }.sumOf { it.currentCredit }))
      }
    }

    if (cy.running) {
      SarimCard(tonalAccent = palette.amber) {
        Text("Processing: ${cy.stage} (${(cy.progress * 100).toInt()}%)", color = palette.amber, fontWeight = FontWeight.Bold)
        LinearProgressIndicator(
          progress = { cy.progress },
          modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)),
          color = palette.red,
          trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
        Text("Please keep the app open until this finishes.", color = palette.textMuted, fontSize = 11.5.sp)
        summary?.modules?.let { modules ->
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
          modules.forEach { m -> CloseYearLiveModuleRow(m, cy.liveRows[m.collection]) }
        }
      }
    }

    if (!cy.running && !isComplete) {
      SarimEntryComposerCard(
        badge = "YEAR-END CLOSE",
        title = "Confirm Year Close",
        subtitle = "Irreversible compaction & encrypted backup",
        accent = palette.red,
        icon = SolarIcons.LockClock,
        footer = {
          Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SarimSecondaryButton(
              text = "Cancel",
              icon = SolarIcons.Close,
              modifier = Modifier.weight(1f),
              onClick = { viewModel.resetCloseYear(); viewModel.closeStandalone() },
            )
            SarimDangerButton(
              text = "Close Financial Year",
              icon = SolarIcons.LockClock,
              enabled = password.isNotBlank(),
              modifier = Modifier.weight(1f),
              onClick = { startClose() },
            )
          }
        },
      ) {
        SarimContextWell(label = "Security Verification", accent = palette.red) {
          Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(SolarIcons.WarningAmber, contentDescription = null, tint = palette.red, modifier = Modifier.size(20.dp))
            Column {
              Text("Irreversible — original records will be compacted", color = palette.red, fontWeight = FontWeight.Bold, fontSize = 13.sp)
              Text("Enter your account password to encrypt the year-end backup and confirm this action.", color = palette.textMuted, fontSize = 12.sp)
            }
          }
          SarimTextField(
            value = password,
            onValueChange = { password = it; viewModel.clearCloseYearError() },
            label = "Account password",
            placeholder = "Account password",
            isPassword = true,
            passwordVisible = showPassword,
            trailingContent = {
              IconButton(onClick = { showPassword = !showPassword }) {
                Icon(if (showPassword) SolarIcons.VisibilityOff else SolarIcons.Visibility, contentDescription = "Toggle password", tint = palette.textMuted)
              }
            },
            testTag = "close_year_confirm_input",
          )
          cy.error?.let { msg ->
            Text(if (cy.wrongPassword) " Incorrect password — please try again." else msg, color = palette.red, fontSize = 12.sp)
          }
        }
      }
    }

    if (result != null) {
      SarimCard(tonalAccent = palette.green) {
        SarimFieldLabel("What was compacted")
        summary?.modules?.forEach { m -> CloseYearModuleRow(m, compacted = result.mergedByCollection[m.collection] ?: 0) }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          SarimStatTile("Collections", result.collectionsCompacted.toString(), Modifier.weight(1f), palette.cyan)
          SarimStatTile("Merged Rec.", result.totalMergedRecords.toString(), Modifier.weight(1f), palette.green)
          SarimStatTile("Backup Safe", if (cy.backupBytes != null) "Yes" else "—", Modifier.weight(1f), palette.amber)
        }
        Text(
          "Merged ${result.removedTotal} historical records into ${result.mergedByCollection.values.sum()} opening-balance records.",
          color = palette.textMuted,
          fontSize = 12.5.sp,
        )
        cy.autoSavedPath?.let { path -> Text("Encrypted backup saved: $path", color = palette.cyan, fontSize = 11.sp) }
        val name = cy.backupName
        val bytes = cy.backupBytes
        if (name != null && bytes != null) {
          Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SarimSecondaryButton(text = "Save Copy", icon = SolarIcons.Download, modifier = Modifier.weight(1f), onClick = { saveCopy(name, bytes) })
            SarimSecondaryButton(
              text = "Share",
              icon = SolarIcons.Share,
              modifier = Modifier.weight(1f),
              onClick = {
                SarimPlatformUiHooks.shareBackupBytes(name, bytes, "Share Year-End Backup").fold(
                  onSuccess = { msg ->
                    if (msg.isNotBlank()) {
                      viewModel.showDialog(AppDialogRequest("Backup Shared", msg, tone = DialogTone.SUCCESS, confirmLabel = "OK", cancelLabel = null))
                    }
                  },
                  onFailure = { err ->
                    viewModel.showDialog(AppDialogRequest("Share Failed", err.message ?: "Unable to share backup.", tone = DialogTone.ERROR, confirmLabel = "OK", cancelLabel = null))
                  },
                )
              },
            )
          }
        }
        if (cy.cloudSyncIncomplete) {
          // Web `cy-sync-warn`: merged and safe on this device, the cloud catches up on its own.
          Row(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(palette.amber.copy(alpha = 0.12f)).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Icon(SolarIcons.Warning, contentDescription = null, tint = palette.amber, modifier = Modifier.size(20.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text("Cloud Sync Incomplete", color = palette.amber, fontWeight = FontWeight.Bold, fontSize = 13.sp)
              Text(
                "Local data is fully merged and safe. Marked rows will re-sync automatically when connectivity is restored, or force a manual sync from Settings.",
                color = palette.textMuted,
                fontSize = 12.sp,
              )
            }
          }
        }
        result.warnings.takeIf { it.isNotEmpty() }?.let { w ->
          Text("Notes: ${w.joinToString("; ")}", color = palette.amber, fontSize = 12.sp)
        }
        SarimPrimaryButton(
          text = "Continue to App",
          icon = SolarIcons.Check,
          onClick = { viewModel.resetCloseYear(); viewModel.closeStandalone() },
        )
      }
    }
  }
}

/** One module of the preview (web `previewRow`); with [compacted] set it also shows the result. */
@Composable
private fun CloseYearModuleRow(m: CloseYearModule, compacted: Int?) {
  val palette = LocalSarimPalette.current
  val muted = !m.hasData
  Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
      Text(m.label, color = if (muted) palette.textMuted else palette.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
      when {
        muted -> SarimChip("skipped", palette.textMuted)
        compacted != null -> SarimChip("$compacted compacted", palette.green)
        else -> SarimChip("${m.recordCount} rec", palette.amber)
      }
    }
    if (m.hasData) {
      Text("→ ${m.mergeNote}", color = palette.cyan, fontSize = 12.sp)
      m.details.forEach { (label, value) ->
        Text("$label: $value", color = palette.textMuted, fontSize = 11.5.sp)
      }
    }
  }
}

/** One module while the close runs (web `liveUpdate`): waiting, then the merged result as soon as it is done. */
@Composable
private fun CloseYearLiveModuleRow(m: CloseYearModule, done: CloseYearLiveRow?) {
  val palette = LocalSarimPalette.current
  Column(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
      Text(m.label, color = if (m.hasData) palette.textPrimary else palette.textMuted, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
      when {
        done != null -> SarimChip("${done.merged} merged", palette.green)
        !m.hasData -> SarimChip("skipped", palette.textMuted)
        else -> SarimChip("waiting", palette.amber)
      }
    }
    if (done != null) {
      Text(
        "${m.recordCount} records → ${done.merged} opening-balance record${if (done.merged == 1) "" else "s"} · ${m.mergeNote}",
        color = palette.cyan,
        fontSize = 11.5.sp,
      )
    }
  }
}

@Composable
private fun PreviewRow(label: String, value: String) {
  val palette = LocalSarimPalette.current
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
    Text(label, color = palette.textMuted, fontSize = 13.sp)
    Text(value, color = palette.textPrimary, style = TabularNumberStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold))
  }
}
