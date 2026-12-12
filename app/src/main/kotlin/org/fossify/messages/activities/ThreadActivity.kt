package org.fossify.messages.activities

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlarmManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
import android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.Telephony
import android.provider.Telephony.Sms.MESSAGE_TYPE_QUEUED
import android.provider.Telephony.Sms.STATUS_NONE
import android.telephony.SmsManager
import android.telephony.SmsMessage
import android.telephony.SubscriptionInfo
import android.text.TextUtils
import android.text.format.DateUtils
import android.text.format.DateUtils.FORMAT_NO_YEAR
import android.text.format.DateUtils.FORMAT_SHOW_DATE
import android.text.format.DateUtils.FORMAT_SHOW_TIME
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MenuItem
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.RelativeLayout
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.content.res.AppCompatResources
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import org.fossify.messages.helpers.stripInvisibleAndTrim
import androidx.core.content.res.ResourcesCompat
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updateLayoutParams
import androidx.documentfile.provider.DocumentFile
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import org.fossify.commons.dialogs.ConfirmationDialog
import org.fossify.commons.dialogs.PermissionRequiredDialog
import org.fossify.commons.dialogs.RadioGroupDialog
import org.fossify.commons.extensions.addBlockedNumber
import org.fossify.commons.extensions.addLockedLabelIfNeeded
import org.fossify.commons.extensions.applyColorFilter
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.copyToClipboard
import org.fossify.commons.extensions.darkenColor
import org.fossify.commons.extensions.formatDate
import org.fossify.commons.extensions.getBottomNavigationBackgroundColor
import org.fossify.commons.extensions.getContrastColor
import org.fossify.commons.extensions.getFilenameFromPath
import org.fossify.commons.extensions.getFilenameFromUri
import org.fossify.messages.extensions.getOptionalPrivateContactsCursor as getMyContactsCursor
import org.fossify.commons.extensions.getMyFileUri
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.getTextSize
import org.fossify.commons.extensions.hideKeyboard
import org.fossify.commons.extensions.insetsController
import org.fossify.commons.extensions.isDynamicTheme
import org.fossify.commons.extensions.isVisible
import org.fossify.commons.extensions.launchActivityIntent
import org.fossify.commons.extensions.maybeShowNumberPickerDialog
import org.fossify.commons.extensions.normalizeString
import org.fossify.commons.extensions.notificationManager
import org.fossify.commons.extensions.onTextChangeListener
import org.fossify.commons.extensions.openRequestExactAlarmSettings
import org.fossify.commons.extensions.realScreenSize
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.extensions.showKeyboard
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.updateTextColors
import org.fossify.commons.extensions.value
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.ContactsHelper
import org.fossify.commons.helpers.ExportResult
import org.fossify.commons.helpers.KEY_PHONE
import org.fossify.commons.helpers.MyContactsContentProvider
import org.fossify.commons.helpers.NavigationIcon
import org.fossify.commons.helpers.PERMISSION_READ_PHONE_STATE
import org.fossify.commons.helpers.SimpleContactsHelper
import org.fossify.commons.helpers.VcfExporter
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.helpers.isSPlus
import org.fossify.commons.models.PhoneNumber
import org.fossify.commons.models.RadioItem
import org.fossify.commons.models.SimpleContact
import org.fossify.messages.BuildConfig
import org.fossify.messages.R
import org.fossify.messages.adapters.AttachmentsAdapter
import org.fossify.messages.adapters.AutoCompleteTextViewAdapter
import org.fossify.messages.adapters.ThreadAdapter
import org.fossify.messages.databinding.ActivityThreadBinding
import org.fossify.messages.databinding.ItemSelectedContactBinding
import org.fossify.messages.dialogs.GroupMessageSendDialog
import org.fossify.messages.dialogs.InvalidNumberDialog
import org.fossify.messages.dialogs.RenameConversationDialog
import org.fossify.messages.dialogs.ScheduleMessageDialog
import org.fossify.messages.dialogs.SimSelectionPopup
import org.fossify.messages.extensions.clearExpiredScheduledMessages
import org.fossify.messages.extensions.config
import org.fossify.messages.extensions.conversationsDB
import org.fossify.messages.extensions.copyToUri
import org.fossify.messages.extensions.createTemporaryThread
import org.fossify.messages.extensions.deleteConversation
import org.fossify.messages.extensions.deleteMessage
import org.fossify.messages.extensions.deleteScheduledMessage
import org.fossify.messages.extensions.deleteSmsDraft
import org.fossify.messages.extensions.dialNumber
import org.fossify.messages.extensions.emptyMessagesRecycleBinForConversation
import org.fossify.messages.extensions.filterNotInByKey
import org.fossify.messages.extensions.getAddresses
import org.fossify.messages.extensions.getDefaultKeyboardHeight
import org.fossify.messages.extensions.getFileSizeFromUri
import org.fossify.messages.extensions.getMessages
import org.fossify.messages.extensions.getPhoneNumbersFromSmsTable
import org.fossify.messages.extensions.getSmsDraft
import org.fossify.messages.extensions.getThreadId
import org.fossify.messages.extensions.getThreadParticipants
import org.fossify.messages.extensions.getThreadTitle
import org.fossify.messages.extensions.indexOfFirstOrNull
import org.fossify.messages.extensions.isGifMimeType
import org.fossify.messages.extensions.isImageMimeType
import org.fossify.messages.extensions.launchConversationDetails
import org.fossify.messages.extensions.getMessagesDB
import org.fossify.messages.services.reconcileNewInboxRows
import org.fossify.messages.extensions.markMessageRead
import org.fossify.messages.extensions.markThreadMessagesRead
import org.fossify.messages.extensions.moveConversationToRecycleBin
import org.fossify.messages.extensions.markThreadMessagesUnread
import org.fossify.messages.extensions.messagesDB
import org.fossify.messages.extensions.moveMessageToRecycleBin
import org.fossify.messages.extensions.onScroll
import org.fossify.messages.extensions.removeDiacriticsIfNeeded
import org.fossify.messages.extensions.renameConversation
import org.fossify.messages.extensions.restoreAllMessagesFromRecycleBinForConversation
import org.fossify.messages.extensions.restoreMessageFromRecycleBin
import org.fossify.messages.extensions.saveSmsDraft
import org.fossify.messages.extensions.showWithAnimation
import org.fossify.messages.extensions.subscriptionManagerCompat
import org.fossify.messages.extensions.syncThreadToLocal
import org.fossify.messages.extensions.toArrayList
import org.fossify.messages.extensions.toSortedMessages
import org.fossify.messages.extensions.updateLastConversationMessage
import org.fossify.messages.extensions.updateScheduledMessagesThreadId
import org.fossify.messages.helpers.CAPTURE_AUDIO_INTENT
import org.fossify.messages.helpers.CAPTURE_PHOTO_INTENT
import org.fossify.messages.helpers.CAPTURE_VIDEO_INTENT
import org.fossify.messages.helpers.FILE_SIZE_NONE
import org.fossify.messages.helpers.IS_LAUNCHED_FROM_SHORTCUT
import org.fossify.messages.helpers.IS_RECYCLE_BIN
import org.fossify.messages.helpers.MESSAGES_LIMIT
import org.fossify.messages.helpers.PICK_CONTACT_INTENT
import org.fossify.messages.helpers.PICK_DOCUMENT_INTENT
import org.fossify.messages.helpers.PICK_PHOTO_INTENT
import org.fossify.messages.helpers.PICK_SAVE_DIR_INTENT
import org.fossify.messages.helpers.PICK_SAVE_FILE_INTENT
import org.fossify.messages.helpers.PICK_VIDEO_INTENT
import org.fossify.messages.helpers.SEARCHED_MESSAGE_ID
import org.fossify.messages.helpers.THREAD_ATTACHMENT_URI
import org.fossify.messages.helpers.THREAD_ATTACHMENT_URIS
import org.fossify.messages.helpers.OPEN_THREAD_ATTACHMENT_PICKER
import org.fossify.messages.helpers.THREAD_ID
import org.fossify.messages.helpers.THREAD_NUMBER
import org.fossify.messages.helpers.THREAD_TEXT
import org.fossify.messages.helpers.THREAD_TITLE
import org.fossify.messages.helpers.PhoneNumberDisplayHelper
import org.fossify.messages.helpers.YellowPageHelper
import org.fossify.messages.helpers.generateRandomId
import org.fossify.messages.forwarding.MultiForwardConfig
import org.fossify.messages.helpers.refreshConversations
import org.fossify.messages.helpers.refreshMessages
import org.fossify.messages.messaging.cancelScheduleSendPendingIntent
import org.fossify.messages.messaging.isLongMmsMessage
import org.fossify.messages.messaging.isShortCodeWithLetters
import org.fossify.messages.messaging.scheduleMessage
import org.fossify.messages.messaging.sendMessageCompat
import org.fossify.messages.models.Attachment
import org.fossify.messages.models.AttachmentSelection
import org.fossify.messages.models.Conversation
import org.fossify.messages.models.Events
import org.fossify.messages.models.Message
import org.fossify.messages.models.MessageAttachment
import org.fossify.messages.models.SIMCard
import org.fossify.messages.models.ThreadItem
import org.fossify.messages.models.ThreadItem.ThreadDateTime
import org.fossify.messages.models.ThreadItem.ThreadError
import org.fossify.messages.models.ThreadItem.ThreadSending
import org.fossify.messages.models.ThreadItem.ThreadSent
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.joda.time.DateTime
import java.io.File

class ThreadActivity : SimpleActivity() {
    private var requiresSimReselection = false
    private var simChangeListener: android.telephony.SubscriptionManager.OnSubscriptionsChangedListener? = null

    @Suppress("DEPRECATION")
    private fun observeSimChanges() {
        if (simChangeListener != null) return
        val listener = object : android.telephony.SubscriptionManager.OnSubscriptionsChangedListener() {
            override fun onSubscriptionsChanged() {
                runOnUiThread { if (!isFinishing && !isDestroyed) setupSIMSelector() }
            }
        }
        runCatching { subscriptionManagerCompat().addOnSubscriptionsChangedListener(listener) }
            .onSuccess { simChangeListener = listener }
    }

    private fun stopObservingSimChanges() {
        simChangeListener?.let { listener ->
            runCatching { subscriptionManagerCompat().removeOnSubscriptionsChangedListener(listener) }
        }
        simChangeListener = null
    }

    private var threadId = 0L
    private var currentSIMCardIndex = 0
    @Volatile private var isActivityVisible = false
    private var refreshedSinceSent = false
    private var threadItems: List<ThreadItem> = emptyList()
    private var bus: EventBus? = null
    private var conversation: Conversation? = null
    private var participants = ArrayList<SimpleContact>()
    private var privateContacts = ArrayList<SimpleContact>()
    private var messages: List<Message> = emptyList()
    private val availableSIMCards = ArrayList<SIMCard>()
    private var pendingAttachmentsToSave: List<Attachment>? = null
    private var capturedImageUri: Uri? = null
    private var loadingOlderMessages = false
    private var allMessagesFetched = false
    private var isJumpingToMessage = false
    private var isRecycleBin = false
    private var isLaunchedFromShortcut = false
    private var skipInitialResumeRefresh = true

    private var isScheduledMessage: Boolean = false
    private var isGroupMessageConfirmationVisible = false
    private var sendInProgress = false
    private var messageToResend: Long? = null
    private var scheduledMessage: Message? = null
    private lateinit var scheduledDateTime: DateTime

    private var isAttachmentPickerVisible = false

    private val binding by viewBinding(ActivityThreadBinding::inflate)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        finish()
        startActivity(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        config.primaryColor = getColor(R.color.miui_action_blue)
        config.accentColor = getColor(R.color.miui_fab_green)
        config.backgroundColor = getColor(R.color.classic_settings_background)
        val threadBg = ContextCompat.getColor(this, R.color.classic_settings_background)
        window.decorView.setBackgroundColor(threadBg)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        @Suppress("DEPRECATION")
        window.statusBarColor = threadBg
        @Suppress("DEPRECATION")
        window.navigationBarColor = threadBg
        setContentView(binding.root)
        findViewById<View>(android.R.id.content)?.setBackgroundColor(threadBg)
        setupOptionsMenu()
        refreshMenuItems()
        setupEdgeToEdge(
            padTopSystem = listOf(binding.threadAppbar),
        )
        setupThreadBottomInsets()
        setupComposerPositionShortcut()
        setupMessagingEdgeToEdge()
        setupMaterialScrollListener(null, binding.threadAppbar)

        val extras = intent.extras
        if (extras == null) {
            toast(org.fossify.commons.R.string.unknown_error_occurred)
            finish()
            return
        }

        threadId = intent.getLongExtra(THREAD_ID, 0L)
        val passedTitle = intent.getStringExtra(THREAD_TITLE)
        val passedNumber = intent.getStringExtra(THREAD_NUMBER)
        if (!passedTitle.isNullOrBlank()) {
            binding.threadTitleText.text = passedTitle
            binding.threadToolbar.title = null
        }
        if (!passedNumber.isNullOrBlank() && passedNumber != passedTitle) {
            binding.threadSubtitleText.text = PhoneNumberDisplayHelper.formatDisplayNumber(passedNumber)
            binding.threadSubtitleText.beVisible()
        }
        isRecycleBin = intent.getBooleanExtra(IS_RECYCLE_BIN, false)
        isLaunchedFromShortcut = intent.getBooleanExtra(IS_LAUNCHED_FROM_SHORTCUT, false)

        try {
            bus = EventBus.getDefault()
            if (bus?.isRegistered(threadEventSubscriber) == false) {
                bus?.register(threadEventSubscriber)
            }
        } catch (_: Throwable) {
        }

        loadConversation()
        setupAttachmentPickerView()
        setupSwipeRefresh()
        hideAttachmentPicker()
        maybeSetupRecycleBinView()
    }

    override fun onResume() {
        super.onResume()
        observeSimChanges()
        val threadBg = ContextCompat.getColor(this, R.color.classic_settings_background)
        setupTopAppBar(
            topAppBar = binding.threadAppbar,
            navigationIcon = NavigationIcon.Arrow,
            topBarColor = Color.TRANSPARENT
        )
        binding.threadAppbar.setBackgroundColor(Color.TRANSPARENT)
        val iconColor = ContextCompat.getColor(this, R.color.text_primary)
        binding.threadToolbar.setNavigationOnClickListener {
            if (!onBackPressedCompat()) {
                finish()
            }
        }
        binding.threadToolbar.navigationIcon?.applyColorFilter(iconColor)
        binding.threadToolbar.overflowIcon?.applyColorFilter(iconColor)
        for (i in 0 until binding.threadToolbar.menu.size()) {
            binding.threadToolbar.menu.getItem(i).icon?.applyColorFilter(iconColor)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        @Suppress("DEPRECATION")
        window.statusBarColor = threadBg
        @Suppress("DEPRECATION")
        window.navigationBarColor = threadBg
        window.decorView.setBackgroundColor(threadBg)
        findViewById<View>(android.R.id.content)?.setBackgroundColor(threadBg)
        updateBackgroundColor(threadBg)
        val insetsController = WindowInsetsControllerCompat(window, window.decorView)
        insetsController.isAppearanceLightStatusBars = true
        insetsController.isAppearanceLightNavigationBars = true
        binding.threadHolder.setBackgroundColor(threadBg)
        binding.threadCoordinator.setBackgroundColor(threadBg)

        isActivityVisible = true
        if (skipInitialResumeRefresh) {
            // loadConversation() on initial entry already triggers setupCachedMessages() + setupThread().
            skipInitialResumeRefresh = false
        } else {
            refreshMessages()
        }

        ensureBackgroundThread {
            val newConv = conversationsDB.getConversationWithThreadId(threadId)
            if (newConv != null) {
                conversation = newConv
                runOnUiThread {
                    setupThreadTitle()
                }
            }

            val smsDraft = getSmsDraft(threadId)
            if (smsDraft.isNotEmpty()) {
                runOnUiThread {
                    binding.messageHolder.threadTypeMessage.setText(smsDraft)
                    binding.messageHolder.threadTypeMessage.setSelection(smsDraft.length)
                }
            }

            // Only messages actually loaded by the visible thread are marked read.
        }

        binding.messageHolder.root.setBackgroundColor(threadBg)
        binding.shortCodeHolder.root.setBackgroundColor(threadBg)
        applyComposerColors()
        setupSIMSelector()
    }

    override fun onPause() {
        stopObservingSimChanges()
        super.onPause()
        saveDraftMessage()
        bus?.post(Events.RefreshConversations())
        isActivityVisible = false
    }

    override fun onStop() {
        super.onStop()
        saveDraftMessage()
    }

    override fun onBackPressedCompat(): Boolean {
        isAttachmentPickerVisible = false
        return if (binding.messageHolder.attachmentPickerHolder.isVisible()) {
            hideAttachmentPicker()
            true
        } else {
            false
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            if (bus?.isRegistered(threadEventSubscriber) == true) {
                bus?.unregister(threadEventSubscriber)
            }
        } catch (_: Throwable) {
        }
    }

    private fun saveDraftMessage() {
        val draftMessage = binding.messageHolder.threadTypeMessage.value
        ensureBackgroundThread {
            if (draftMessage.isNotEmpty() && getAttachmentSelections().isEmpty()) {
                saveSmsDraft(draftMessage, threadId)
            } else {
                deleteSmsDraft(threadId)
            }
        }
    }

    private fun refreshMenuItems() {
        val effectiveNumber = getEffectivePhoneNumber()
        val hasDialableNumber = effectiveNumber.any { it.isDigit() }
        val iconColor = ContextCompat.getColor(this, R.color.text_primary)
        binding.threadToolbar.navigationIcon?.applyColorFilter(iconColor)
        binding.threadToolbar.overflowIcon?.applyColorFilter(iconColor)
        binding.threadToolbar.menu.apply {
            findItem(R.id.delete).isVisible = threadItems.isNotEmpty()
            findItem(R.id.restore).isVisible = threadItems.isNotEmpty() && isRecycleBin
            findItem(R.id.rename_conversation).isVisible =
                participants.size > 1 && conversation != null && !isRecycleBin
            findItem(R.id.conversation_details).isVisible = conversation != null && !isRecycleBin
            findItem(R.id.block_number).title =
                addLockedLabelIfNeeded(org.fossify.commons.R.string.block_number)
            findItem(R.id.block_number).isVisible = !isRecycleBin
            findItem(R.id.dial_number).isVisible = hasDialableNumber && !isRecycleBin
            findItem(R.id.manage_people).isVisible = !isSpecialNumber() && !isRecycleBin
            findItem(R.id.mark_as_unread).isVisible = threadItems.isNotEmpty() && !isRecycleBin

            // allow saving number in cases when we don't have it stored yet
            findItem(R.id.add_number_to_contact).isVisible =
                participants.size <= 1 && effectiveNumber.isNotEmpty() && (participants.firstOrNull()?.name == effectiveNumber || participants.isEmpty()) && !isRecycleBin
            findItem(R.id.copy_number).isVisible =
                effectiveNumber.isNotEmpty() && !isRecycleBin

            for (i in 0 until size()) {
                getItem(i).icon?.applyColorFilter(iconColor)
            }
        }
    }

    private fun setupOptionsMenu() {
        binding.threadToolbar.setOnMenuItemClickListener { menuItem ->
            return@setOnMenuItemClickListener handleMenuItemAction(menuItem)
        }
    }

    private fun handleMenuItemAction(menuItem: MenuItem): Boolean {
        when (menuItem.itemId) {
            R.id.block_number -> tryBlocking()
            R.id.delete -> askConfirmDelete()
            R.id.restore -> askConfirmRestoreAll()
            R.id.rename_conversation -> renameConversation()
            R.id.conversation_details -> launchConversationDetails(threadId)
            R.id.add_number_to_contact -> addNumberToContact()
            R.id.copy_number -> copyNumberToClipboard()
            R.id.dial_number -> dialNumber()
            R.id.manage_people -> managePeople()
            R.id.mark_as_unread -> markAsUnread()
            else -> return false
        }

        return true
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, resultData: Intent?) {
        super.onActivityResult(requestCode, resultCode, resultData)
        if (resultCode != Activity.RESULT_OK) return
        val data = resultData?.data
        messageToResend = null

        if (requestCode == CAPTURE_PHOTO_INTENT && capturedImageUri != null) {
            addAttachment(capturedImageUri!!)
        } else if (data != null) {
            when (requestCode) {
                CAPTURE_VIDEO_INTENT,
                PICK_DOCUMENT_INTENT,
                CAPTURE_AUDIO_INTENT,
                PICK_PHOTO_INTENT,
                PICK_VIDEO_INTENT -> {
                    persistAttachmentReadPermission(resultData)
                    addAttachment(data)
                }

                PICK_CONTACT_INTENT -> addContactAttachment(data)
                PICK_SAVE_FILE_INTENT -> saveAttachments(resultData)
                PICK_SAVE_DIR_INTENT -> saveAttachments(resultData)
            }
        }
    }

    private fun setupCachedMessages(callback: () -> Unit) {
        ensureBackgroundThread {
            messages = try {
                if (isRecycleBin) {
                    messagesDB.getThreadMessagesFromRecycleBin(threadId)
                } else {
                    if (config.useRecycleBin) {
                        messagesDB.getLatestNonRecycledThreadMessages(threadId, MESSAGES_LIMIT)
                    } else {
                        messagesDB.getLatestThreadMessages(threadId, MESSAGES_LIMIT)
                    }
                }
            } catch (e: Exception) {
                emptyList()
            }
            clearExpiredScheduledMessages(threadId, messages)
            messages = messages.toSortedMessages()
            if (messages.size > MESSAGES_LIMIT) {
                messages = messages.takeLast(MESSAGES_LIMIT)
            }

            setupParticipants()
            setupAdapter()

            runOnUiThread {
                if (messages.isEmpty() && !isSpecialNumber()) {
                    window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
                    binding.messageHolder.threadTypeMessage.requestFocus()
                }

                setupThreadTitle()
                setupSIMSelector()
                updateMessageType()
                callback()
            }
        }
    }

    private fun setupThread(callback: () -> Unit) {
        if (conversation == null && isLaunchedFromShortcut) {
            if (isTaskRoot) {
                Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    startActivity(this)
                }
            }
            finish()
            return
        }
        ensureBackgroundThread {
            val privateCursor = getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true)
            privateContacts = MyContactsContentProvider.getSimpleContacts(this, privateCursor)
            setupParticipants() // 提前初始化参与者，确保能拿到号码

            val cachedMessagesCode = messages.hashCode()
            val cachedSnapshot = messages.associateBy { it.getStableId() }
            if (!isRecycleBin) {
                val number = participants.firstOrNull()?.phoneNumbers?.firstOrNull()?.normalizedNumber
                val synBase = org.fossify.messages.services.IncomingSmsService.SYNTHETIC_MESSAGE_BASE
                val synThreadBase = org.fossify.messages.services.IncomingSmsService.SYNTHETIC_THREAD_BASE
                if (threadId >= synThreadBase && !number.isNullOrBlank()) {
                    val resolvedThreadId = runCatching { getThreadId(number) }.getOrDefault(0L)
                    if (resolvedThreadId in 1L until synThreadBase && resolvedThreadId != threadId) {
                        val oldSynThreadId = threadId
                        threadId = resolvedThreadId
                        messages = messages.map { msg ->
                            if (msg.threadId == oldSynThreadId) {
                                val migrated = msg.copy(threadId = resolvedThreadId)
                                runCatching { messagesDB.insertOrUpdate(migrated) }
                                migrated
                            } else {
                                msg
                            }
                        }
                        removeEmptySyntheticThread(oldSynThreadId)
                    }
                }
                val providerMessages = try {
                    getMessages(threadId, address = number)
                } catch (e: SecurityException) {
                    android.util.Log.w("ThreadActivity", "READ_SMS not granted, using cached messages only")
                    ArrayList()
                }
                val realProviderMsgs = providerMessages.filter { it.id < synBase }
                val paired = if (messages.any { !it.isMMS && !it.isScheduled && it.id >= synBase }) {
                    reconcileLocalSms(realProviderMsgs)
                } else emptyMap()
                val remainingCached = currentCachedRows(messages, paired)
                if (paired.isNotEmpty() && threadId in 1L until synThreadBase) {
                    runCatching { syncThreadToLocal(threadId, address = number.orEmpty()) }
                }
                messages = (remainingCached + providerMessages)
                    .associateBy { it.getStableId() }
                    .values
                    .toList()
                if (config.useRecycleBin) {
                    val recycledMessages = messagesDB.getThreadMessagesFromRecycleBin(threadId)
                    messages = messages.filterNotInByKey(recycledMessages) { it.getStableId() }
                }
                messages = messages.toSortedMessages()
            }

            val providerParticipantsChanged = reconcileProviderParticipants()
            val hasParticipantWithoutName = participants.any { contact ->
                contact.phoneNumbers.map { it.normalizedNumber }.contains(contact.name)
            }

            try {
                if (canReuseLoadedThread(providerParticipantsChanged, cachedMessagesCode, hasParticipantWithoutName)) {
                    setupAdapter()
                    runOnUiThread {
                        setupSIMSelector()
                        callback()
                    }
                    return@ensureBackgroundThread
                }
            } catch (ignored: Exception) {
            }

            setupParticipants()

            // check if no participant came from a privately stored contact in Simple Contacts
            if (privateContacts.isNotEmpty()) {
                val senderNumbersToReplace = HashMap<String, String>()
                participants.filter { it.doesHavePhoneNumber(it.name) }.forEach { participant ->
                    privateContacts.firstOrNull { it.doesHavePhoneNumber(participant.phoneNumbers.first().normalizedNumber) }
                        ?.apply {
                            senderNumbersToReplace[participant.phoneNumbers.first().normalizedNumber] =
                                name
                            participant.name = name
                            participant.photoUri = photoUri
                        }
                }

                messages.forEach { message ->
                    if (senderNumbersToReplace.keys.contains(message.senderName)) {
                        message.senderName = senderNumbersToReplace[message.senderName]!!
                    }
                }
            }

            if (participants.isEmpty()) {
                val name = intent.getStringExtra(THREAD_TITLE) ?: ""
                val number = intent.getStringExtra(THREAD_NUMBER)
                if (number == null) {
                    toast(org.fossify.commons.R.string.unknown_error_occurred)
                    finish()
                    return@ensureBackgroundThread
                }

                val phoneNumber = PhoneNumber(number, 0, "", number)
                val contact = SimpleContact(
                    rawId = 0,
                    contactId = 0,
                    name = name,
                    photoUri = "",
                    phoneNumbers = arrayListOf(phoneNumber),
                    birthdays = ArrayList(),
                    anniversaries = ArrayList()
                )
                participants.add(contact)
            }

            if (!isRecycleBin && messages.isNotEmpty()) {
                // Persist only rows that are new or changed versus the Room snapshot loaded on
                // entry; unchanged rows are not rewritten on every open.
                val changedMessages = messages.filter { cachedSnapshot[it.getStableId()] != it }
                changedMessages.chunked(30).forEach { currentMessages ->
                    messagesDB.insertMessages(*currentMessages.toTypedArray())
                }
            }

            setupAdapter()
            runOnUiThread {
                setupThreadTitle()
                setupSIMSelector()
                refreshMenuItems()
                callback()
            }
        }
    }

    private fun canReuseLoadedThread(
        providerParticipantsChanged: Boolean,
        cachedMessagesCode: Int,
        hasParticipantWithoutName: Boolean,
    ): Boolean {
        if (providerParticipantsChanged || participants.isEmpty() || hasParticipantWithoutName) {
            return false
        }

        return messages.hashCode() == cachedMessagesCode
    }

    private fun getOrCreateThreadAdapter(): ThreadAdapter {
        var currAdapter = binding.threadMessagesList.adapter
        if (currAdapter == null) {
            currAdapter = ThreadAdapter(
                activity = this,
                recyclerView = binding.threadMessagesList,
                itemClick = { handleItemClick(it) },
                isRecycleBin = isRecycleBin,
                deleteMessages = { messages, toRecycleBin, fromRecycleBin ->
                    deleteMessages(
                        messages,
                        toRecycleBin,
                        fromRecycleBin
                    )
                }
            )

            binding.threadMessagesList.adapter = currAdapter
        }
        return currAdapter as ThreadAdapter
    }

    private fun setupAdapter() {
        val latestThreadItems = getThreadItems()

        runOnUiThread {
            threadItems = latestThreadItems
            refreshMenuItems()
            getOrCreateThreadAdapter().apply {
                val layoutManager = binding.threadMessagesList.layoutManager as LinearLayoutManager
                val lastPosition = itemCount - 1
                val lastVisiblePosition = layoutManager.findLastVisibleItemPosition()
                val shouldScrollToBottom =
                    currentList.lastOrNull() != latestThreadItems.lastOrNull() &&
                            lastPosition - lastVisiblePosition == 1
                updateMessages(latestThreadItems, if (shouldScrollToBottom) lastPosition else -1)
            }
        }
    }

    private var hasInitializedContactAutoComplete = false
    private fun setupContactAutoCompleteIfNeeded() {
        if (hasInitializedContactAutoComplete) return
        hasInitializedContactAutoComplete = true
        SimpleContactsHelper(this).getAvailableContacts(false) { contacts ->
            contacts.addAll(privateContacts)
            runOnUiThread {
                val adapter = AutoCompleteTextViewAdapter(this, contacts)
                binding.addContactOrNumber.setAdapter(adapter)
                binding.addContactOrNumber.imeOptions = EditorInfo.IME_ACTION_NEXT
                binding.addContactOrNumber.setOnItemClickListener { _, _, position, _ ->
                    val autoAdapter = binding.addContactOrNumber.adapter as? AutoCompleteTextViewAdapter
                        ?: return@setOnItemClickListener
                    val selectedContact = autoAdapter.resultList.getOrNull(position)
                        ?: return@setOnItemClickListener
                    maybeShowNumberPickerDialog(selectedContact.phoneNumbers) { phoneNumber ->
                        val contactWithSelectedNumber = selectedContact.copy(
                            phoneNumbers = arrayListOf(phoneNumber)
                        )
                        addSelectedContact(contactWithSelectedNumber)
                    }
                }

                binding.addContactOrNumber.onTextChangeListener {
                    binding.confirmInsertedNumber.beVisibleIf(it.length > 2)
                }
            }
        }

        runOnUiThread {
            binding.confirmInsertedNumber.setOnClickListener {
                val number = binding.addContactOrNumber.value
                val phoneNumber = PhoneNumber(number, 0, "", number)
                val contact = SimpleContact(
                    rawId = number.hashCode(),
                    contactId = number.hashCode(),
                    name = number,
                    photoUri = "",
                    phoneNumbers = arrayListOf(phoneNumber),
                    birthdays = ArrayList(),
                    anniversaries = ArrayList()
                )
                addSelectedContact(contact)
            }
        }
    }

    private fun scrollToBottom() {
        val position = getOrCreateThreadAdapter().currentList.lastIndex
        if (position >= 0) {
            binding.threadMessagesList.smoothScrollToPosition(position)
        }
    }

    private fun setupScrollListener() {
        binding.threadMessagesList.onScroll(
            onScrolled = { dx, dy ->
                tryLoadMoreMessages()
                val layoutManager = binding.threadMessagesList.layoutManager as LinearLayoutManager
                val lastVisibleItemPosition = layoutManager.findLastCompletelyVisibleItemPosition()
                val isCloseToBottom =
                    lastVisibleItemPosition >= getOrCreateThreadAdapter().itemCount - SCROLL_TO_BOTTOM_FAB_LIMIT
                val fab = binding.scrollToBottomFab
                if (isCloseToBottom) fab.hide() else fab.show()
            },
            onScrollStateChanged = { newState ->
                if (newState == RecyclerView.SCROLL_STATE_IDLE) tryLoadMoreMessages()
            }
        )
    }

    private fun handleItemClick(any: Any) {
        when {
            any is Message && any.isScheduled -> showScheduledMessageInfo(any)
            any is ThreadError -> {
                binding.messageHolder.threadTypeMessage.setText(any.messageText)
                messageToResend = any.messageId
            }
        }
    }

    private fun deleteMessages(
        messagesToRemove: List<Message>,
        toRecycleBin: Boolean,
        fromRecycleBin: Boolean,
    ) {
        val messagesToRemoveSet = messagesToRemove.toSet()
        val deletePosition = threadItems.indexOf(messagesToRemove.first())
        messages = messages.toSortedMessages()
            .filterNot { it in messagesToRemoveSet }
        val latestThreadItems = getThreadItems()
        val hasMessages = messages.isNotEmpty()

        runOnUiThread {
            threadItems = latestThreadItems
            if (!hasMessages) {
                finish()
            } else {
                getOrCreateThreadAdapter().apply {
                    updateMessages(latestThreadItems, scrollPosition = deletePosition)
                    finishActMode()
                }
            }
        }

        messagesToRemove.forEach { message ->
            val messageId = message.id
            if (message.isScheduled) {
                deleteScheduledMessage(messageId, message.isMMS)
                cancelScheduleSendPendingIntent(messageId)
            } else {
                if (toRecycleBin) {
                    moveMessageToRecycleBin(messageId, message.isMMS)
                } else if (fromRecycleBin) {
                    restoreMessageFromRecycleBin(messageId, message.isMMS)
                } else {
                    deleteMessage(messageId, message.isMMS)
                }
            }
        }
        updateLastConversationMessage(threadId)

        // move all scheduled messages to a temporary thread when there are no real messages left
        if (messages.isNotEmpty() && messages.all { it.isScheduled }) {
            val scheduledMessage = messages.last()
            val fakeThreadId = generateRandomId()
            createTemporaryThread(scheduledMessage, fakeThreadId, conversation)
            updateScheduledMessagesThreadId(messages, fakeThreadId)
            threadId = fakeThreadId
        }
    }

    private fun jumpToMessage(messageId: Long) {
        if (messages.any { it.id == messageId }) {
            val index = threadItems.indexOfFirst { (it as? Message)?.id == messageId }
            if (index != -1) binding.threadMessagesList.smoothScrollToPosition(index)
            return
        }

        ensureBackgroundThread {
            if (loadingOlderMessages) return@ensureBackgroundThread
            loadingOlderMessages = true
            isJumpingToMessage = true

            var cutoff = messages.toSortedMessages().firstOrNull()?.date ?: Int.MAX_VALUE
            var found = false
            var loops = 0

            // not the best solution, but this will do for now.
            while (!found && !allMessagesFetched) {
                if (fetchOlderMessages(cutoff).isEmpty() || loops >= 1000) break
                val messageSnapshot = messages.toSortedMessages()
                cutoff = messageSnapshot.first().date
                found = messageSnapshot.any { it.id == messageId }
                loops++
            }

            val latestThreadItems = getThreadItems()
            runOnUiThread {
                threadItems = latestThreadItems
                loadingOlderMessages = false
                val index = latestThreadItems.indexOfFirst { (it as? Message)?.id == messageId }
                getOrCreateThreadAdapter().updateMessages(
                    newMessages = latestThreadItems, scrollPosition = index, smoothScroll = true
                )
                isJumpingToMessage = false
            }
        }
    }

    private fun tryLoadMoreMessages() {
        if (isJumpingToMessage) return
        val layoutManager = binding.threadMessagesList.layoutManager as LinearLayoutManager
        if (layoutManager.findFirstVisibleItemPosition() <= PREFETCH_THRESHOLD) {
            loadMoreMessages()
        }
    }

    private fun loadMoreMessages() {
        val messageSnapshot = messages.toSortedMessages()
        if (messageSnapshot.isEmpty() || allMessagesFetched || loadingOlderMessages) return
        loadingOlderMessages = true
        val cutoff = messageSnapshot.first().date
        ensureBackgroundThread {
            fetchOlderMessages(cutoff)
            val latestThreadItems = getThreadItems()
            runOnUiThread {
                threadItems = latestThreadItems
                loadingOlderMessages = false
                getOrCreateThreadAdapter().updateMessages(latestThreadItems)
            }
        }
    }

    private fun fetchOlderMessages(cutoff: Int): List<Message> {
        val number = participants.firstOrNull()?.phoneNumbers?.firstOrNull()?.normalizedNumber
        val olderFromProvider = try {
            getMessages(threadId, address = number, dateFrom = cutoff)
        } catch (_: SecurityException) { ArrayList() }
        val olderFromLocal = messagesDB.getOlderThreadMessages(threadId, cutoff, MESSAGES_LIMIT)
        val messageSnapshot = messages.toSortedMessages()
        val older = (olderFromLocal + olderFromProvider)
            .associateBy { it.getStableId() }
            .values
            .toList()
            .filterNotInByKey(messageSnapshot) { it.getStableId() }

        if (older.isEmpty()) {
            allMessagesFetched = true
            return older
        }

        messages = (older + messageSnapshot).toSortedMessages()
        return older
    }

    private fun loadConversation() {
        handlePermission(PERMISSION_READ_PHONE_STATE) { granted ->
            if (!granted) toast("未授予电话权限，仍可查看短信；选择发送卡时可重新授权")
            run {
                setupButtons()
                setupConversation()
                setupCachedMessages {
                    setupThread {
                        val searchedMessageId = intent.getLongExtra(SEARCHED_MESSAGE_ID, -1L)
                        intent.removeExtra(SEARCHED_MESSAGE_ID)
                        if (searchedMessageId != -1L) {
                            jumpToMessage(searchedMessageId)
                        }
                    }
                    setupScrollListener()
                }
            }
        }
    }

    private fun setupConversation() {
        ensureBackgroundThread {
            conversation = conversationsDB.getConversationWithThreadId(threadId)
        }
    }

    private fun setupButtons() = binding.apply {
        updateTextColors(threadHolder)
        val threadBg = ContextCompat.getColor(this@ThreadActivity, R.color.classic_settings_background)
        threadHolder.setBackgroundColor(threadBg)
        threadCoordinator.setBackgroundColor(threadBg)
        messageHolder.root.setBackgroundColor(threadBg)
        shortCodeHolder.root.setBackgroundColor(threadBg)
        val textColor = getProperTextColor()

        binding.messageHolder.apply {
            applyComposerColors()
            threadSendMessage.setTextColor(Color.WHITE)
            threadSendMessage.compoundDrawables.forEach {
                it?.applyColorFilter(Color.WHITE)
            }

            confirmManageContacts.applyColorFilter(textColor)
            threadAddAttachment.applyColorFilter(ContextCompat.getColor(this@ThreadActivity, R.color.text_primary))
            threadTypeMessage.setTextColor(ContextCompat.getColor(this@ThreadActivity, R.color.text_primary))
            threadTypeMessage.setHintTextColor(ContextCompat.getColor(this@ThreadActivity, R.color.text_tertiary))

            val properPrimaryColor = Color.rgb(29, 206, 56)
            threadMessagesFastscroller.updateColors(properPrimaryColor)

            threadCharacterCounter.beVisibleIf(config.showCharacterCounter)
            threadCharacterCounter.setTextSize(TypedValue.COMPLEX_UNIT_PX, getTextSize())

            threadTypeMessage.setTextSize(TypedValue.COMPLEX_UNIT_PX, getTextSize())
            threadSendMessage.setOnClickListener {
                sendMessage()
            }

            threadSendMessage.setOnLongClickListener {
                if (!isScheduledMessage) {
                    launchScheduleSendDialog()
                }
                true
            }

            threadSendMessage.isClickable = false
            threadTypeMessage.onTextChangeListener {
                messageToResend = null
                checkSendMessageAvailability()
                val messageString = if (config.useSimpleCharacters) {
                    it.normalizeString()
                } else {
                    it
                }
                val messageLength = SmsMessage.calculateLength(messageString, false)
                @SuppressLint("SetTextI18n")
                threadCharacterCounter.text = "${messageLength[2]}/${messageLength[0]}"
            }

            if (config.sendOnEnter) {
                threadTypeMessage.inputType = EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES
                threadTypeMessage.imeOptions = EditorInfo.IME_ACTION_SEND
                threadTypeMessage.setOnEditorActionListener { _, action, _ ->
                    if (action == EditorInfo.IME_ACTION_SEND) {
                        dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                        return@setOnEditorActionListener true
                    }
                    false
                }

                threadTypeMessage.setOnKeyListener { _, keyCode, event ->
                    if (keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_UP) {
                        sendMessage()
                        return@setOnKeyListener true
                    }
                    false
                }
            }

            confirmManageContacts.setOnClickListener {
                hideKeyboard()
                threadAddContacts.beGone()

                val numbers = HashSet<String>()
                participants.forEach { contact ->
                    contact.phoneNumbers.forEach {
                        numbers.add(it.normalizedNumber)
                    }
                }

                val newThreadId = getThreadId(numbers)
                if (threadId != newThreadId) {
                    hideKeyboard()
                    Intent(this@ThreadActivity, ThreadActivity::class.java).apply {
                        putExtra(THREAD_ID, newThreadId)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        startActivity(this)
                    }
                }
            }

            threadTypeMessage.setText(intent.getStringExtra(THREAD_TEXT))
            threadAddAttachment.setOnClickListener {
                if (attachmentPickerHolder.isVisible()) {
                    isAttachmentPickerVisible = false
                    hideAttachmentPicker()
                    window.insetsController(binding.messageHolder.threadTypeMessage)
                        .show(WindowInsetsCompat.Type.ime())
                } else {
                    isAttachmentPickerVisible = true
                    showAttachmentPicker()
                    window.insetsController(binding.messageHolder.threadTypeMessage)
                        .hide(WindowInsetsCompat.Type.ime())
                }
                binding.messageHolder.threadTypeMessage.requestApplyInsets()
            }

            if (intent.getBooleanExtra(OPEN_THREAD_ATTACHMENT_PICKER, false)) {
                intent.removeExtra(OPEN_THREAD_ATTACHMENT_PICKER)
                threadAddAttachment.performClick()
            }

            if (intent.extras?.containsKey(THREAD_ATTACHMENT_URI) == true) {
                val uri = intent.getStringExtra(THREAD_ATTACHMENT_URI)!!.toUri()
                addAttachment(uri)
            } else if (intent.extras?.containsKey(THREAD_ATTACHMENT_URIS) == true) {
                val attachmentUris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(THREAD_ATTACHMENT_URIS, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(THREAD_ATTACHMENT_URIS)
                }
                attachmentUris?.forEach {
                    addAttachment(it)
                }
            }
            scrollToBottomFab.setOnClickListener {
                scrollToBottom()
            }
            scrollToBottomFab.backgroundTintList = ColorStateList.valueOf(getBottomBarColor())
            scrollToBottomFab.applyColorFilter(textColor)
        }

        setupScheduleSendUi()
    }

    private fun askForExactAlarmPermissionIfNeeded(callback: () -> Unit = {}) {
        if (isSPlus()) {
            val alarmManager: AlarmManager = getSystemService(ALARM_SERVICE) as AlarmManager
            if (alarmManager.canScheduleExactAlarms()) {
                callback()
            } else {
                PermissionRequiredDialog(
                    activity = this,
                    textId = org.fossify.commons.R.string.allow_alarm_scheduled_messages,
                    positiveActionCallback = {
                        openRequestExactAlarmSettings(BuildConfig.APPLICATION_ID)
                    },
                )
            }
        } else {
            callback()
        }
    }

    private fun applyComposerColors() = binding.messageHolder.apply {
        root.setBackgroundColor(
            ContextCompat.getColor(this@ThreadActivity, R.color.classic_settings_background)
        )
        threadTypeMessage.background = AppCompatResources.getDrawable(
            this@ThreadActivity,
            R.drawable.floating_dock_input_background
        )
        threadAddAttachment.background = AppCompatResources.getDrawable(
            this@ThreadActivity,
            R.drawable.floating_dock_circle_background
        )
        threadSendMessage.background = AppCompatResources.getDrawable(
            this@ThreadActivity,
            R.drawable.floating_dock_circle_background
        )
        threadTypeMessage.setTextColor(ContextCompat.getColor(this@ThreadActivity, R.color.text_primary))
        threadTypeMessage.setHintTextColor(ContextCompat.getColor(this@ThreadActivity, R.color.text_tertiary))
    }

    private fun hasOnlyScheduledMessages(): Boolean {
        return messages.isNotEmpty() && messages.all { it.isScheduled }
    }

    private fun getProviderThreadParticipants(): ArrayList<SimpleContact>? {
        if (isRecycleBin || threadId <= 0L || hasOnlyScheduledMessages()) {
            return null
        }

        return getThreadParticipants(threadId, null).takeIf { it.isNotEmpty() }
    }

    private fun reconcileProviderParticipants(): Boolean {
        val providerParticipants = getProviderThreadParticipants() ?: return false
        val participantsChanged = participants.getAddresses() != providerParticipants.getAddresses()
        participants = providerParticipants

        if (participantsChanged) {
            runOnUiThread {
                maybeDisableShortCodeReply()
            }
        }

        return participantsChanged
    }

    private fun setupParticipants() {
        if (participants.isEmpty()) {
            participants = if (messages.isEmpty()) {
                val intentNumbers = getPhoneNumbersFromIntent()
                val participants = getThreadParticipants(threadId, null)
                fixParticipantNumbers(participants, intentNumbers)
            } else {
                getProviderThreadParticipants() ?: messages.first().participants
            }
            runOnUiThread {
                maybeDisableShortCodeReply()
            }
        }
    }

    private fun isSpecialNumber(): Boolean = false

    private fun maybeDisableShortCodeReply() {
        binding.shortCodeHolder.root.beGone()
        binding.messageHolder.root.beVisible()
    }

    private fun getEffectivePhoneNumber(): String {
        return conversation?.phoneNumber?.takeIf { it.isNotBlank() }
            ?: getPhoneNumbersFromIntent().firstOrNull { it.isNotBlank() }
            ?: participants.firstOrNull()?.phoneNumbers?.firstOrNull()?.normalizedNumber?.takeIf { it.isNotBlank() }
            ?: participants.firstOrNull()?.phoneNumbers?.firstOrNull()?.value?.takeIf { it.isNotBlank() }
            ?: messages.firstOrNull { it.senderPhoneNumber.isNotBlank() }?.senderPhoneNumber
            ?: (if (threadId != 0L) getPhoneNumbersFromSmsTable(threadId).firstOrNull() else null)
            ?: ""
    }

    private fun setupThreadTitle() {
        val number = getEffectivePhoneNumber()
        var title = conversation?.title?.takeIf { it.isNotEmpty() }
            ?: participants.getThreadTitle()

        if (title.isBlank() || title.equals(number, ignoreCase = true) || title.replace("+", "").replace(" ", "").replace("-", "").all { it.isDigit() }) {
            val passedTitle = intent.getStringExtra(THREAD_TITLE)?.takeIf { it.isNotBlank() }
            val isPassedTitleValid = passedTitle != null && !passedTitle.equals(number, ignoreCase = true) && !passedTitle.replace("+", "").replace(" ", "").replace("-", "").all { it.isDigit() }
            if (isPassedTitleValid) {
                title = passedTitle
            } else {
                val yellow = YellowPageHelper.lookup(this, number, conversation?.snippet)
                if (yellow != null) {
                    title = yellow.brand
                } else {
                    title = PhoneNumberDisplayHelper.formatDisplayNumber(title.ifBlank { number })
                }
            }
        }

        binding.threadToolbar.title = null
        binding.threadTitleText.text = title
        // Like Huawei/MIUI: show phone under yellow-page / contact name when it differs.
        val isGroup = conversation?.isGroupConversation == true || participants.size > 1
        val showNumberAsSubtitle = !isGroup
            && number.isNotBlank()
            && !title.equals(number, ignoreCase = true)
            && !title.contains(number)
        
        if (showNumberAsSubtitle) {
            binding.threadSubtitleText.text = PhoneNumberDisplayHelper.formatDisplayNumber(number)
            binding.threadSubtitleText.beVisible()
        } else {
            binding.threadSubtitleText.beGone()
        }
    }

    @SuppressLint("MissingPermission")
    private fun setupSIMSelector() {
        val simRead = runCatching { subscriptionManagerCompat().activeSubscriptionInfoList.orEmpty() }
        val availableSIMs = simRead.getOrDefault(emptyList())
            .filter { it.subscriptionId >= 0 && it.simSlotIndex >= 0 }
            .sortedBy { it.simSlotIndex }
        val previousSubId = availableSIMCards.getOrNull(currentSIMCardIndex)?.subscriptionId
        if (previousSubId != null && availableSIMs.none { it.subscriptionId == previousSubId }) {
            requiresSimReselection = true
        }
        val simDisplayConfig = MultiForwardConfig(applicationContext)
        availableSIMCards.clear()

        if (availableSIMs.isEmpty()) {
            val detail = when (simRead.exceptionOrNull()) {
                is SecurityException -> "缺少电话权限，点击授权后重试"
                null -> "未读取到可用 SIM 卡，请检查卡是否启用后重试"
                else -> "SIM 卡信息读取失败，点击重试"
            }
            binding.messageHolder.threadSelectSimIcon.beVisible()
            binding.messageHolder.threadSelectSimNumber.beVisible()
            binding.messageHolder.threadSelectSimNumber.text = "?"
            binding.messageHolder.threadSelectSimNumber.setTextColor(Color.WHITE)
            binding.messageHolder.threadSelectSimNumber.contentDescription = detail
            binding.messageHolder.threadSelectSimIcon.contentDescription = detail
            val retry = {
                toast(detail)
                handlePermission(PERMISSION_READ_PHONE_STATE) { granted ->
                    if (granted) setupSIMSelector()
                }
            }
            binding.messageHolder.threadSelectSimIcon.setOnClickListener { retry() }
            binding.messageHolder.threadSelectSimNumber.setOnClickListener { retry() }
            return
        }

        availableSIMs.forEach { subscriptionInfo ->
            val slotIndex = subscriptionInfo.simSlotIndex
            val systemLabel = subscriptionInfo.carrierName?.toString()
                ?.takeIf(String::isNotBlank)
                ?: subscriptionInfo.displayName?.toString().orEmpty()
            val simCard = SIMCard(
                id = slotIndex + 1,
                subscriptionId = subscriptionInfo.subscriptionId,
                label = simDisplayConfig.customSimLabel(slotIndex).ifBlank { systemLabel },
                phoneNumber = simDisplayConfig.customSimNumber(slotIndex)
                    .ifBlank { subscriptionInfo.number.orEmpty() },
            )
            availableSIMCards.add(simCard)
        }

        // 安全收集当前会话的可能号码（多重回退，不因陌生号码/未保存联系人而中断）
        val numbers = ArrayList<String>()
        participants.forEach { contact ->
            contact.phoneNumbers.forEach {
                if (it.normalizedNumber.isNotBlank()) {
                    numbers.add(it.normalizedNumber)
                }
            }
            if (contact.name.isNotBlank() && contact.name.any(Char::isDigit)) {
                numbers.add(contact.name.trim())
            }
        }
        if (numbers.isEmpty()) {
            intent.getStringExtra(THREAD_NUMBER)?.takeIf(String::isNotBlank)?.let { numbers.add(it) }
        }
        if (numbers.isEmpty()) {
            conversation?.phoneNumber?.takeIf(String::isNotBlank)?.let { numbers.add(it) }
        }
        if (numbers.isEmpty()) {
            messages.lastOrNull { it.senderPhoneNumber.isNotBlank() }?.let { numbers.add(it.senderPhoneNumber) }
        }

        // 计算当前适用的 SIM 卡索引（即使 numbers 为空也安全回退，绝不提前 return）
        currentSIMCardIndex = getProperSimIndex(availableSIMs, numbers)
            .coerceIn(0, (availableSIMCards.size - 1).coerceAtLeast(0))

        // 只要有卡可用，卡号选择器图标和数字就必须 100% 保持可见与可点击
        binding.messageHolder.threadSelectSimIcon.beVisible()
        binding.messageHolder.threadSelectSimNumber.beVisible()

        val showSelector = {
            SimSelectionPopup(
                context = this,
                cards = availableSIMCards,
                selectedIndex = currentSIMCardIndex,
            ) { selectedIndex ->
                currentSIMCardIndex = selectedIndex
                requiresSimReselection = false
                val currentSIMCard = availableSIMCards[selectedIndex]
                binding.messageHolder.threadSelectSimNumber.text = currentSIMCard.id.toString()
                binding.messageHolder.threadSelectSimNumber.contentDescription = currentSIMCard.label
                binding.messageHolder.threadSelectSimIcon.contentDescription = currentSIMCard.label
                numbers.forEach {
                    config.saveUseSIMIdAtNumber(it, currentSIMCard.subscriptionId)
                }
            }.show(binding.messageHolder.threadTypeMessage)
        }
        binding.messageHolder.threadSelectSimIcon.setOnClickListener { showSelector() }
        binding.messageHolder.threadSelectSimNumber.setOnClickListener { showSelector() }

        binding.messageHolder.threadSelectSimNumber.setTextColor(Color.WHITE)
        try {
            @SuppressLint("SetTextI18n")
            val currentCard = availableSIMCards.getOrNull(currentSIMCardIndex) ?: availableSIMCards.first()
            binding.messageHolder.threadSelectSimNumber.text = if (requiresSimReselection) "?" else currentCard.id.toString()
            binding.messageHolder.threadSelectSimNumber.contentDescription = currentCard.label
            binding.messageHolder.threadSelectSimIcon.contentDescription = currentCard.label
        } catch (e: Exception) {
            showErrorToast(e)
        }
    }

    @SuppressLint("MissingPermission")
    private fun getProperSimIndex(
        availableSIMs: List<SubscriptionInfo>,
        numbers: List<String>,
    ): Int {
        val targetNumber = numbers.firstOrNull()
        val userPreferredSimIdx = if (!targetNumber.isNullOrBlank()) {
            val userPreferredSimId = config.getUseSIMIdAtNumber(targetNumber)
            availableSIMs.indexOfFirstOrNull { it.subscriptionId == userPreferredSimId }
        } else {
            null
        }

        val lastMessage = messages.lastOrNull()
        val senderPreferredSimIdx = if (lastMessage?.isReceivedMessage() == true) {
            availableSIMs.indexOfFirstOrNull { it.subscriptionId == lastMessage.subscriptionId }
        } else {
            null
        }

        val defaultSmsSubscriptionId = SmsManager.getDefaultSmsSubscriptionId()
        val systemPreferredSimIdx = if (defaultSmsSubscriptionId >= 0) {
            availableSIMs.indexOfFirstOrNull { it.subscriptionId == defaultSmsSubscriptionId }
        } else {
            null
        }

        return userPreferredSimIdx ?: senderPreferredSimIdx ?: systemPreferredSimIdx ?: 0
    }

    private fun tryBlocking() {
        blockNumber()
    }

    private fun blockNumber() {
        val numbers = participants.getAddresses()
        val numbersString = TextUtils.join(", ", numbers)
        val question = String.format(
            resources.getString(org.fossify.commons.R.string.block_confirmation),
            numbersString
        )

        ConfirmationDialog(this, question) {
            ensureBackgroundThread {
                numbers.forEach {
                    addBlockedNumber(it)
                }
                refreshConversations()
                finish()
            }
        }
    }

    private fun askConfirmDelete() {
        val confirmationMessage = R.string.delete_whole_conversation_confirmation
        ConfirmationDialog(this, getString(confirmationMessage)) {
            ensureBackgroundThread {
                if (isRecycleBin) {
                    emptyMessagesRecycleBinForConversation(threadId)
                } else if (config.useRecycleBin) {
                    moveConversationToRecycleBin(threadId)
                } else {
                    deleteConversation(threadId)
                }
                runOnUiThread {
                    refreshConversations()
                    finish()
                }
            }
        }
    }

    private fun askConfirmRestoreAll() {
        ConfirmationDialog(this, getString(R.string.restore_confirmation)) {
            ensureBackgroundThread {
                restoreAllMessagesFromRecycleBinForConversation(threadId)
                runOnUiThread {
                    refreshConversations()
                    finish()
                }
            }
        }
    }

    private fun dialNumber() {
        val phoneNumber = getEffectivePhoneNumber()
        if (phoneNumber.isNotBlank()) {
            dialNumber(phoneNumber)
        }
    }

    private fun copyNumberToClipboard() {
        val phoneNumber = getEffectivePhoneNumber()
        if (phoneNumber.isNotBlank()) {
            copyToClipboard(phoneNumber)
        }
    }

    private fun managePeople() {
        if (binding.threadAddContacts.isVisible()) {
            hideKeyboard()
            binding.threadAddContacts.beGone()
        } else {
            setupContactAutoCompleteIfNeeded()
            showSelectedContacts()
            binding.threadAddContacts.beVisible()
            binding.addContactOrNumber.requestFocus()
            showKeyboard(binding.addContactOrNumber)
        }
    }

    private fun showSelectedContacts() {
        val properPrimaryColor = getProperPrimaryColor()

        val views = ArrayList<View>()
        participants.forEach { contact ->
            ItemSelectedContactBinding.inflate(layoutInflater).apply {
                val selectedContactBg =
                    AppCompatResources.getDrawable(
                        this@ThreadActivity,
                        R.drawable.item_selected_contact_background
                    )
                (selectedContactBg as LayerDrawable).findDrawableByLayerId(R.id.selected_contact_bg)
                    .applyColorFilter(properPrimaryColor)
                selectedContactHolder.background = selectedContactBg

                selectedContactName.text = contact.name
                selectedContactName.setTextColor(properPrimaryColor.getContrastColor())
                selectedContactRemove.applyColorFilter(properPrimaryColor.getContrastColor())

                selectedContactRemove.setOnClickListener {
                    if (contact.rawId != participants.first().rawId) {
                        removeSelectedContact(contact.rawId)
                    }
                }
                views.add(root)
            }
        }
        showSelectedContact(views)
    }

    private fun addSelectedContact(contact: SimpleContact) {
        binding.addContactOrNumber.setText("")
        if (participants.map { it.rawId }.contains(contact.rawId)) {
            return
        }

        participants.add(contact)
        showSelectedContacts()
        updateMessageType()
    }

    private fun markAsUnread() {
        ensureBackgroundThread {
            conversationsDB.markUnread(threadId)
            markThreadMessagesUnread(threadId)
            runOnUiThread {
                finish()
                bus?.post(Events.RefreshConversations())
            }
        }
    }

    private fun addNumberToContact() {
        val phoneNumber =
            participants.firstOrNull()?.phoneNumbers?.firstOrNull()?.normalizedNumber ?: return
        Intent().apply {
            action = Intent.ACTION_INSERT_OR_EDIT
            type = "vnd.android.cursor.item/contact"
            putExtra(KEY_PHONE, phoneNumber)
            launchActivityIntent(this)
        }
    }

    private fun renameConversation() {
        val conv = conversation ?: return
        RenameConversationDialog(this, conv) { title ->
            ensureBackgroundThread {
                conversation = renameConversation(conv, newTitle = title)
                runOnUiThread {
                    setupThreadTitle()
                }
            }
        }
    }

    private fun shouldShowThreadDateTime(
        message: Message,
        prevMessage: Message?,
        prevDateTime: Int,
        prevSIMId: Int,
    ): Boolean {
        if (prevMessage == null) return true
        val isDirectionChanged = message.isReceivedMessage() != prevMessage.isReceivedMessage()
        val isSentFromDifferentKnownSIM =
            prevSIMId != -1 && message.subscriptionId != -1 && prevSIMId != message.subscriptionId
        val isTimeDiffLarge = message.date - prevDateTime > MIN_DATE_TIME_DIFF_SECS
        return isTimeDiffLarge || isDirectionChanged || isSentFromDifferentKnownSIM
    }

    @SuppressLint("MissingPermission")
    private fun getThreadItems(): List<ThreadItem> {
        if (isFinishing) {
            return emptyList()
        }

        val messageSnapshot = messages.toSortedMessages()
        val items = ArrayList<ThreadItem>()

        val subscriptionIdToSimId = HashMap<Int, String>()
        subscriptionIdToSimId[-1] = "?"
        runCatching { subscriptionManagerCompat().activeSubscriptionInfoList }.getOrNull()
            ?.forEach { subscriptionInfo ->
                val slot = subscriptionInfo.simSlotIndex
                if (slot >= 0) {
                    subscriptionIdToSimId[subscriptionInfo.subscriptionId] = "${slot + 1}"
                }
            }

        var prevMessage: Message? = null
        var prevDateTime = 0
        var prevSIMId = -2
        val unreadItems = ArrayList<Message>()
        val cnt = messageSnapshot.size
        for (i in 0 until cnt) {
            val message = messageSnapshot.getOrNull(i) ?: continue
            // do not show the date/time above every message, only if the difference between the 2 messages is at least MIN_DATE_TIME_DIFF_SECS,
            // or if the message is sent from a different SIM / direction changed
            if (shouldShowThreadDateTime(message, prevMessage, prevDateTime, prevSIMId)) {
                val simCardID = subscriptionIdToSimId[message.subscriptionId] ?: "?"
                items.add(ThreadDateTime(message.date, simCardID, message.isReceivedMessage()))
                prevDateTime = message.date
            }
            items.add(message)
            prevMessage = message

            if (message.type == Telephony.Sms.MESSAGE_TYPE_FAILED) {
                items.add(ThreadError(message.id, message.body))
            }

            if (message.type == Telephony.Sms.MESSAGE_TYPE_OUTBOX) {
                items.add(ThreadSending(message.id))
            }

            if (!message.read) {
                unreadItems.add(message)
            }

            if (i == cnt - 1 && (message.type == Telephony.Sms.MESSAGE_TYPE_SENT)) {
                items.add(
                    ThreadSent(
                        messageId = message.id,
                        delivered = message.status == Telephony.Sms.STATUS_COMPLETE
                    )
                )
            }
            prevSIMId = message.subscriptionId
        }

        if (isActivityVisible && unreadItems.isNotEmpty()) {
            ensureBackgroundThread {
                try {
                    for (item in unreadItems) {
                        if (!isActivityVisible) break
                        synchronized(org.fossify.messages.helpers.SmsNotificationReadGuard.lock(threadId)) {
                            if (isActivityVisible) {
                                markMessageRead(item.id, item.isMMS)
                                if (messagesDB.countUnreadNonRecycledInboxMessages(threadId) == 0) {
                                    notificationManager.cancel(threadId.hashCode())
                                }
                            }
                        }
                    }
                    synchronized(org.fossify.messages.helpers.SmsNotificationReadGuard.lock(threadId)) {
                        getMessagesDB().runInTransaction {
                            if (isActivityVisible && messagesDB.countUnreadNonRecycledInboxMessages(threadId) == 0) {
                                conversationsDB.markRead(threadId)
                            }
                        }
                    }
                } catch (error: Exception) {
                    android.util.Log.w("ThreadActivity", "Mark-read failed", error)
                } finally {
                    // Refresh after the writes, including partial completion on provider failure.
                    bus?.post(Events.RefreshConversations())
                }
            }
        }

        return items
    }

    @Suppress("DEPRECATION")
    private fun launchActivityForResult(
        intent: Intent,
        requestCode: Int,
        @StringRes error: Int = org.fossify.commons.R.string.no_app_found,
    ) {
        hideKeyboard()
        try {
            startActivityForResult(intent, requestCode)
        } catch (e: ActivityNotFoundException) {
            showErrorToast(getString(error))
        } catch (e: Exception) {
            showErrorToast(e)
        }
    }

    private fun getAttachmentsDir(): File {
        return File(cacheDir, "attachments").apply {
            if (!exists()) {
                mkdirs()
            }
        }
    }

    private fun launchCapturePhotoIntent() {
        val imageFile = File.createTempFile("attachment_", ".jpg", getAttachmentsDir())
        capturedImageUri = getMyFileUri(imageFile)
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, capturedImageUri)
            addFlags(FLAG_GRANT_READ_URI_PERMISSION or FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        launchActivityForResult(intent, CAPTURE_PHOTO_INTENT)
    }

    private fun launchCaptureVideoIntent() {
        val intent = Intent(MediaStore.ACTION_VIDEO_CAPTURE)
        launchActivityForResult(intent, CAPTURE_VIDEO_INTENT)
    }

    private fun launchCaptureAudioIntent() {
        val intent = Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION)
        launchActivityForResult(intent, CAPTURE_AUDIO_INTENT)
    }

    private fun launchGetContentIntent(mimeTypes: Array<String>, requestCode: Int) {
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes)
            addFlags(FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            launchActivityForResult(this, requestCode)
        }
    }

    private fun persistAttachmentReadPermission(resultData: Intent) {
        val uri = resultData.data ?: return
        val flags = resultData.flags and FLAG_GRANT_READ_URI_PERMISSION
        if (flags == 0) {
            return
        }

        try {
            contentResolver.takePersistableUriPermission(uri, FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // Some providers grant only temporary access. Immediate sending still works.
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun launchPickContactIntent() {
        Intent(Intent.ACTION_PICK).apply {
            type = ContactsContract.Contacts.CONTENT_TYPE
            launchActivityForResult(this, PICK_CONTACT_INTENT)
        }
    }

    private fun addContactAttachment(contactUri: Uri) {
        ensureBackgroundThread {
            val contact = ContactsHelper(this).getContactFromUri(contactUri)
            if (contact != null) {
                val outputFile = File(getAttachmentsDir(), "${contact.contactId}.vcf")
                val outputStream = outputFile.outputStream()

                VcfExporter().exportContacts(
                    activity = this,
                    outputStream = outputStream,
                    contacts = arrayListOf(contact),
                    showExportingToast = false,
                ) {
                    if (it == ExportResult.EXPORT_OK) {
                        val vCardUri = getMyFileUri(outputFile)
                        runOnUiThread {
                            addAttachment(vCardUri)
                        }
                    } else {
                        toast(org.fossify.commons.R.string.unknown_error_occurred)
                    }
                }
            } else {
                toast(org.fossify.commons.R.string.unknown_error_occurred)
            }
        }
    }

    private fun getAttachmentsAdapter(): AttachmentsAdapter? {
        val adapter = binding.messageHolder.threadAttachmentsRecyclerview.adapter
        return adapter as? AttachmentsAdapter
    }

    private fun getAttachmentSelections() = getAttachmentsAdapter()?.attachments ?: emptyList()

    private fun isForbiddenPrivateAttachmentUri(uri: Uri): Boolean {
        val scheme = uri.scheme
        if (scheme.equals("file", ignoreCase = true) || (scheme == null && uri.path?.startsWith("/") == true)) {
            val rawPath = uri.path ?: return true
            val canonicalPath = runCatching { File(rawPath).canonicalPath }.getOrNull() ?: return true
            val privateDirs = listOfNotNull(
                applicationInfo.dataDir,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) applicationInfo.deviceProtectedDataDir else null
            ).map { dir -> runCatching { File(dir).canonicalPath }.getOrDefault(dir) }
            if (privateDirs.any { dir -> canonicalPath == dir || canonicalPath.startsWith("$dir${File.separator}") }) {
                return true
            }
            val myUid = android.os.Process.myUid()
            val ownedBySelf = runCatching { android.system.Os.stat(canonicalPath).st_uid == myUid }.getOrDefault(false) ||
                runCatching { android.system.Os.lstat(rawPath).st_uid == myUid }.getOrDefault(false)
            if (ownedBySelf) {
                return true
            }
        }
        return false
    }

    private fun addAttachment(uri: Uri) {
        if (isForbiddenPrivateAttachmentUri(uri)) {
            toast(org.fossify.commons.R.string.unknown_error_occurred)
            return
        }
        val id = uri.toString()
        if (getAttachmentSelections().any { it.id == id }) {
            toast(R.string.duplicate_item_warning)
            return
        }

        val mimeType = contentResolver.getType(uri)
        if (mimeType == null) {
            toast(org.fossify.commons.R.string.unknown_error_occurred)
            return
        }
        val isImage = mimeType.isImageMimeType()
        val isGif = mimeType.isGifMimeType()
        if (isGif || !isImage) {
            // is it assumed that images will always be compressed below the max MMS size limit
            val fileSize = getFileSizeFromUri(uri)
            val mmsFileSizeLimit = config.mmsFileSizeLimit
            if (mmsFileSizeLimit != FILE_SIZE_NONE && fileSize > mmsFileSizeLimit) {
                toast(R.string.attachment_sized_exceeds_max_limit, length = Toast.LENGTH_LONG)
                return
            }
        }

        var adapter = getAttachmentsAdapter()
        if (adapter == null) {
            adapter = AttachmentsAdapter(
                activity = this,
                recyclerView = binding.messageHolder.threadAttachmentsRecyclerview,
                onAttachmentsRemoved = {
                    binding.messageHolder.threadAttachmentsRecyclerview.beGone()
                    checkSendMessageAvailability()
                },
                onReady = { checkSendMessageAvailability() }
            )
            binding.messageHolder.threadAttachmentsRecyclerview.adapter = adapter
        }

        binding.messageHolder.threadAttachmentsRecyclerview.beVisible()
        val attachment = AttachmentSelection(
            id = id,
            uri = uri,
            mimetype = mimeType,
            filename = getFilenameFromUri(uri),
            isPending = isImage && !isGif
        )
        adapter.addAttachment(attachment)
        checkSendMessageAvailability()
    }

    private fun saveAttachments(resultData: Intent) {
        val destinationUri = resultData.data ?: return
        val toSave = pendingAttachmentsToSave
        if (toSave.isNullOrEmpty()) return
        runCatching {
            applicationContext.contentResolver.takePersistableUriPermission(
                destinationUri, FLAG_GRANT_READ_URI_PERMISSION or FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        ensureBackgroundThread {
            try {
                if (DocumentsContract.isTreeUri(destinationUri)) {
                    val outputDir = DocumentFile.fromTreeUri(this, destinationUri)
                        ?: return@ensureBackgroundThread
                    toSave.forEach { attachment ->
                        val documentFile = outputDir.createFile(
                            attachment.mimetype,
                            attachment.filename.takeIf { it.isNotBlank() }
                                ?: attachment.uriString.getFilenameFromPath()
                        ) ?: return@forEach
                        copyToUri(src = attachment.getUri(), dst = documentFile.uri)
                    }
                } else {
                    copyToUri(toSave.first().getUri(), destinationUri)
                }

                toast(org.fossify.commons.R.string.file_saved)
            } catch (e: Exception) {
                showErrorToast(e)
            } finally {
                pendingAttachmentsToSave = null
            }
        }
    }

    private fun checkSendMessageAvailability() {
        binding.messageHolder.apply {
            if (!sendInProgress && (threadTypeMessage.text!!.isNotEmpty() ||
                    (getAttachmentSelections().isNotEmpty() && !getAttachmentSelections().any { it.isPending }))) {
                threadSendMessage.isEnabled = true
                threadSendMessage.isClickable = true
                threadSendMessage.alpha = 1f
            } else {
                threadSendMessage.isEnabled = false
                threadSendMessage.isClickable = false
                threadSendMessage.alpha = 0.5f
            }
            updateSendButtonDrawable()
        }

        updateMessageType()
    }

    private fun sendMessage() {
        var text = binding.messageHolder.threadTypeMessage.value
        if (text.isEmpty() && getAttachmentSelections().isEmpty()) {
            showErrorToast(getString(org.fossify.commons.R.string.unknown_error_occurred))
            return
        }
        scrollToBottom()

        text = removeDiacriticsIfNeeded(text)

        val subscriptionId = availableSIMCards.getOrNull(currentSIMCardIndex)?.subscriptionId
            ?: SmsManager.getDefaultSmsSubscriptionId()

        if (isScheduledMessage) {
            sendScheduledMessage(text, subscriptionId)
        } else if (!confirmGroupMessageSendIfNeeded()) {
            sendNormalMessage(text, subscriptionId)
        }
    }

    private fun confirmGroupMessageSendIfNeeded(): Boolean {
        if (config.isGroupMessageMmsPreferenceResolved ||
            participants.getAddresses().distinct().size < 2
        ) {
            return false
        }
        if (isGroupMessageConfirmationVisible) {
            return true
        }

        isGroupMessageConfirmationVisible = true
        GroupMessageSendDialog(
            activity = this,
            callback = { sendAsGroupMms ->
                config.sendGroupMessageMMS = sendAsGroupMms
                sendMessage()
            },
            onDismiss = { isGroupMessageConfirmationVisible = false }
        )
        return true
    }

    private fun sendScheduledMessage(text: String, subscriptionId: Int) {
        if (scheduledDateTime.millis < System.currentTimeMillis() + 1000L) {
            toast(R.string.must_pick_time_in_the_future)
            launchScheduleSendDialog(scheduledDateTime)
            return
        }

        if (confirmGroupMessageSendIfNeeded()) {
            return
        }

        refreshedSinceSent = false
        try {
            ensureBackgroundThread {
                val messageId = scheduledMessage?.id ?: generateRandomId()
                val message = buildScheduledMessage(text, subscriptionId, messageId)
                if (messages.isEmpty()) {
                    // create a temporary thread until a real message is sent
                    threadId = message.threadId
                    createTemporaryThread(message, message.threadId, conversation)
                }
                val conversation = conversationsDB.getConversationWithThreadId(threadId)
                if (conversation != null) {
                    val nowSeconds = (System.currentTimeMillis() / 1000).toInt()
                    conversationsDB.insertOrUpdate(
                        conversation.copy(
                            date = nowSeconds,
                            snippet = message.body
                        )
                    )
                }
                scheduleMessage(message)
                insertOrUpdateMessage(message)

                runOnUiThread {
                    clearCurrentMessage()
                    hideScheduleSendUi()
                    scheduledMessage = null
                }
            }
        } catch (e: Exception) {
            showErrorToast(
                e.localizedMessage ?: getString(org.fossify.commons.R.string.unknown_error_occurred)
            )
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun sendNormalMessage(text: String, subscriptionId: Int, onSubmitted: (() -> Unit)? = null) {
        if (sendInProgress) return
        // Revalidate the selected identity immediately before sending. Do not switch
        // a stale selection to another subscription, which may incur charges there.
        val activeCards = runCatching {
            try {
                subscriptionManagerCompat().activeSubscriptionInfoList.orEmpty()
            } catch (_: SecurityException) {
                emptyList() // Fail closed: never switch the sending SIM implicitly.
            }
        }
        if (requiresSimReselection || subscriptionId < 0 || activeCards.isFailure ||
            activeCards.getOrDefault(emptyList()).none { it.subscriptionId == subscriptionId }) {
            toast("发送卡不可用或无法读取，请检查电话权限并重新选择 SIM 卡")
            setupSIMSelector()
            return
        }
        val addresses = participants.getAddresses()
        val attachments = buildMessageAttachments()
        val draftText = binding.messageHolder.threadTypeMessage.value
        val draftAttachments = getAttachmentSelections().toList()
        val resendMessageId = messageToResend

        try {
            refreshedSinceSent = false
            sendInProgress = true
            checkSendMessageAvailability()
            ensureBackgroundThread {
                try {
                    sendMessageCompat(
                        text = text,
                        addresses = addresses,
                        subId = subscriptionId,
                        attachments = attachments,
                        messageId = resendMessageId,
                        propagateErrors = true,
                        triggerType = org.fossify.messages.models.SmsSendTriggerType.THREAD
                    )
                } catch (e: Exception) {
                    runOnUiThread {
                        sendInProgress = false
                        checkSendMessageAvailability()
                        showErrorToast(e)
                    }
                    return@ensureBackgroundThread
                }

                onSubmitted?.invoke()
                runOnUiThread {
                    sendInProgress = false
                    if (binding.messageHolder.threadTypeMessage.value == draftText &&
                        getAttachmentSelections() == draftAttachments
                    ) {
                        clearCurrentMessage()
                    } else {
                        checkSendMessageAvailability()
                    }
                }
                try {
                    val number = addresses.firstOrNull()
                    val synced = syncThreadToLocal(threadId, address = number)
                    val localMsgs = messagesDB.getThreadMessages(threadId)

                    // Prefer the local pending record when the same provider key is present.
                    val byId = (localMsgs + synced).associateBy { it.getStableId() }.toMutableMap()
                    messages = byId.values.toList().toSortedMessages()

                    val newItems = getThreadItems()
                    runOnUiThread {
                        threadItems = newItems
                        getOrCreateThreadAdapter().updateMessages(newItems, newItems.lastIndex)
                        if (!refreshedSinceSent) {
                            refreshMessages()
                        }
                    }
                    refreshConversations()
                } catch (e: Exception) {
                    android.util.Log.w("ThreadActivity", "SMS submitted; local refresh failed: ${e.javaClass.simpleName}")
                }
            }
        } catch (e: Exception) {
            sendInProgress = false
            checkSendMessageAvailability()
            showErrorToast(e)
        }
    }

    private fun clearCurrentMessage() {
        binding.messageHolder.threadTypeMessage.setText("")
        getAttachmentsAdapter()?.clear()
        checkSendMessageAvailability()
    }

    private fun insertOrUpdateMessage(message: Message) {
        val updatedMessages = messages.toSortedMessages().toMutableList()
        val messageIndex = updatedMessages.indexOfFirst { it.id == message.id && it.isMMS == message.isMMS }
        if (messageIndex != -1) {
            updatedMessages[messageIndex] = message
        } else {
            updatedMessages.add(message)
        }
        messages = updatedMessages.toSortedMessages()

        val newItems = getThreadItems()
        runOnUiThread {
            threadItems = newItems
            getOrCreateThreadAdapter().updateMessages(newItems, newItems.lastIndex)
        }
        if (!refreshedSinceSent) {
            refreshMessages()
        }
        ensureBackgroundThread {
            messagesDB.insertOrUpdate(message)
        }
    }

    // show selected contacts, properly split to new lines when appropriate
    // based on https://stackoverflow.com/a/13505029/1967672
    private fun showSelectedContact(views: ArrayList<View>) {
        binding.selectedContacts.removeAllViews()
        var newLinearLayout = LinearLayout(this)
        newLinearLayout.layoutParams =
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        newLinearLayout.orientation = LinearLayout.HORIZONTAL

        val sideMargin =
            (binding.selectedContacts.layoutParams as RelativeLayout.LayoutParams).leftMargin
        val mediumMargin = resources.getDimension(org.fossify.commons.R.dimen.medium_margin).toInt()
        val parentWidth = realScreenSize.x - sideMargin * 2
        val firstRowWidth =
            parentWidth - resources.getDimension(org.fossify.commons.R.dimen.normal_icon_size)
                .toInt() + sideMargin / 2
        var widthSoFar = 0
        var isFirstRow = true

        for (i in views.indices) {
            val layout = LinearLayout(this)
            layout.orientation = LinearLayout.HORIZONTAL
            layout.gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
            layout.layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            views[i].measure(0, 0)

            var params = LayoutParams(views[i].measuredWidth, LayoutParams.WRAP_CONTENT)
            params.setMargins(0, 0, mediumMargin, 0)
            layout.addView(views[i], params)
            layout.measure(0, 0)
            widthSoFar += views[i].measuredWidth + mediumMargin

            val checkWidth = if (isFirstRow) firstRowWidth else parentWidth
            if (widthSoFar >= checkWidth) {
                isFirstRow = false
                binding.selectedContacts.addView(newLinearLayout)
                newLinearLayout = LinearLayout(this)
                newLinearLayout.layoutParams =
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                newLinearLayout.orientation = LinearLayout.HORIZONTAL
                params = LayoutParams(layout.measuredWidth, layout.measuredHeight)
                params.topMargin = mediumMargin
                newLinearLayout.addView(layout, params)
                widthSoFar = layout.measuredWidth
            } else {
                if (!isFirstRow) {
                    (layout.layoutParams as LayoutParams).topMargin = mediumMargin
                }
                newLinearLayout.addView(layout)
            }
        }
        binding.selectedContacts.addView(newLinearLayout)
    }

    private fun removeSelectedContact(id: Int) {
        participants =
            participants.filter { it.rawId != id }.toMutableList() as ArrayList<SimpleContact>
        showSelectedContacts()
        updateMessageType()
    }

    private fun getPhoneNumbersFromIntent(): ArrayList<String> {
        val numberFromIntent = intent.getStringExtra(THREAD_NUMBER)
        val numbers = ArrayList<String>()

        if (numberFromIntent != null) {
            if (numberFromIntent.startsWith('[') && numberFromIntent.endsWith(']')) {
                val type = object : TypeToken<List<String>>() {}.type
                numbers.addAll(Gson().fromJson(numberFromIntent, type))
            } else {
                numbers.add(numberFromIntent)
            }
        }
        return numbers
    }

    private fun fixParticipantNumbers(
        participants: ArrayList<SimpleContact>,
        properNumbers: ArrayList<String>,
    ): ArrayList<SimpleContact> {
        for (number in properNumbers) {
            for (participant in participants) {
                participant.phoneNumbers = participant.phoneNumbers.map {
                    val numberWithoutPlus = number.replace("+", "")
                    if (numberWithoutPlus == it.normalizedNumber.trim()) {
                        if (participant.name == it.normalizedNumber) {
                            participant.name = number
                        }
                        PhoneNumber(number, 0, "", number)
                    } else {
                        PhoneNumber(it.normalizedNumber, 0, "", it.normalizedNumber)
                    }
                } as ArrayList<PhoneNumber>
            }
        }

        return participants
    }

    fun saveMMS(attachments: List<Attachment>) {
        pendingAttachmentsToSave = attachments
        if (attachments.size == 1) {
            val attachment = attachments.first()
            Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                type = attachment.mimetype
                addCategory(Intent.CATEGORY_OPENABLE)
                putExtra(Intent.EXTRA_TITLE, attachment.uriString.split("/").last())
                launchActivityForResult(
                    intent = this,
                    requestCode = PICK_SAVE_FILE_INTENT,
                    error = org.fossify.commons.R.string.system_service_disabled
                )
            }
        } else {
            Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                launchActivityForResult(
                    intent = this,
                    requestCode = PICK_SAVE_DIR_INTENT,
                    error = org.fossify.commons.R.string.system_service_disabled
                )
            }
        }
    }

    private val threadEventSubscriber = object {
        @Subscribe(threadMode = ThreadMode.ASYNC)
        fun onRefreshMessages(@Suppress("unused") event: Events.RefreshMessages) {
            refreshMessages()
        }
    }

    fun refreshMessages() {
        if (isRecycleBin) {
            return
        }

        refreshedSinceSent = true
        allMessagesFetched = false

        ensureBackgroundThread {
            val synBase = org.fossify.messages.services.IncomingSmsService.SYNTHETIC_MESSAGE_BASE
            val messageSnapshot = messages.toSortedMessages()
            val lastMaxSmsId = messageSnapshot
                .filter { !it.isScheduled && !it.isMMS && it.id < synBase }
                .maxByOrNull { it.id }?.id ?: 0L
            val lastMaxMmsId = messageSnapshot
                .filter { !it.isScheduled && it.isMMS && it.id < synBase }
                .maxByOrNull { it.id }?.id ?: 0L
            val providerParticipantsChanged = reconcileProviderParticipants()
            val resolvedThreadId = getThreadId(participants.getAddresses().toSet())
                .takeIf { it > 0L } ?: threadId
            val number = participants.firstOrNull()?.phoneNumbers?.firstOrNull()?.normalizedNumber
            val newMessages = try {
                getMessages(resolvedThreadId, address = number, includeScheduledMessages = false)
            } catch (_: SecurityException) { ArrayList() }
            val synThreadBase = org.fossify.messages.services.IncomingSmsService.SYNTHETIC_THREAD_BASE
            if (messageSnapshot.isNotEmpty() && messageSnapshot.all { it.isScheduled } && newMessages.isNotEmpty()) {
                // update scheduled messages with real thread id
                threadId = resolvedThreadId
                updateScheduledMessagesThreadId(
                    messages = messageSnapshot.filter { it.threadId != threadId },
                    newThreadId = threadId
                )
            } else if (
                threadId >= synThreadBase &&
                resolvedThreadId > 0L &&
                resolvedThreadId < synThreadBase &&
                newMessages.isNotEmpty()
            ) {
                val oldSynThreadId = threadId
                threadId = resolvedThreadId
                removeEmptySyntheticThread(oldSynThreadId)
            }

            val localCached = try {
                if (config.useRecycleBin) {
                    messagesDB.getLatestNonRecycledThreadMessages(threadId, MESSAGES_LIMIT)
                } else {
                    messagesDB.getLatestThreadMessages(threadId, MESSAGES_LIMIT)
                }
            } catch (_: Exception) {
                emptyList()
            }
            val realMsgs = newMessages.filter { it.id < synBase }
            val synthetics = (messageSnapshot + localCached)
                .filter { it.id >= synBase && !it.isScheduled }
                .distinctBy { it.getStableId() }
            val paired = if (synthetics.isEmpty()) emptyMap() else reconcileLocalSms(realMsgs)
            val reconciledRealIds = paired.values.map { it.id }.toSet()
            val activeSynthetics = currentCachedRows(synthetics, paired)

            messages = newMessages.apply {
                addAll(activeSynthetics)
                val scheduledMessages = messagesDB.getScheduledThreadMessages(threadId)
                addAll(scheduledMessages)
                if (config.useRecycleBin) {
                    val recycledMessages = messagesDB.getThreadMessagesFromRecycleBin(threadId).toSet()
                    removeAll(recycledMessages)
                }
            }.distinctBy { it.getStableId() }.toSortedMessages()

            messages.filter {
                val threshold = if (it.isMMS) lastMaxMmsId else lastMaxSmsId
                !it.isScheduled && it.id < synBase && (it.id > threshold || (!it.isMMS && it.id in reconciledRealIds))
            }.forEach { latestMessage ->
                messagesDB.insertOrIgnore(latestMessage)
            }
            if (reconciledRealIds.isNotEmpty()) {
                runCatching { syncThreadToLocal(threadId, address = number) }
            }

            setupAdapter()
            runOnUiThread {
                if (providerParticipantsChanged) {
                    setupThreadTitle()
                }
                setupSIMSelector()
            }
        }
    }

    // A background sync may have consumed a draft after the adapter snapshot but before
    // this refresh. Do not put the deleted row back on screen from stale memory.
    private fun currentCachedRows(rows: List<Message>, paired: Map<Long, Message>): List<Message> {
        val base = org.fossify.messages.services.IncomingSmsService.SYNTHETIC_MESSAGE_BASE
        val drafts = rows.filter { !it.isMMS && !it.isScheduled && it.id >= base && it.id !in paired }
            .map { it.id }
        val present = runCatching {
            drafts.chunked(400).flatMap { messagesDB.getExistingSmsIds(it) }.toSet()
        }.getOrElse { drafts.toSet() }
        return rows.filter { it.isMMS || it.isScheduled || it.id < base || it.id in present }
    }

    private fun removeEmptySyntheticThread(oldThread: Long) {
        runCatching {
            getMessagesDB().runInTransaction {
                if (!messagesDB.hasThreadMessages(oldThread)) conversationsDB.deleteThreadId(oldThread)
            }
        }
    }

    private fun reconcileLocalSms(provider: List<Message>): Map<Long, Message> = runCatching {
        var paired = emptyMap<Long, Message>()
        getMessagesDB().runInTransaction {
            paired = reconcileNewInboxRows(provider)
            paired.values.forEach { real ->
                check(messagesDB.insertOrIgnore(real) != -1L) { "provider_sms_already_imported" }
            }
        }
        paired
    }.getOrDefault(emptyMap())

    private fun isMmsMessage(text: String): Boolean {
        val isGroupMms = participants.size > 1 && config.sendGroupMessageMMS
        val isLongMmsMessage = isLongMmsMessage(text)
        return getAttachmentSelections().isNotEmpty() || isGroupMms || isLongMmsMessage
    }

    private fun updateMessageType() {
        val text = binding.messageHolder.threadTypeMessage.text.toString()
        val stringId = if (isMmsMessage(text)) {
            R.string.mms
        } else {
            R.string.sms
        }
        binding.messageHolder.threadSendMessage.setText(stringId)
    }

    private fun showScheduledMessageInfo(message: Message) {
        val items = arrayListOf(
            RadioItem(TYPE_EDIT, getString(R.string.update_message)),
            RadioItem(TYPE_SEND, getString(R.string.send_now)),
            RadioItem(TYPE_DELETE, getString(org.fossify.commons.R.string.delete))
        )
        RadioGroupDialog(
            activity = this,
            items = items,
            titleId = R.string.scheduled_message
        ) { any ->
            when (any as Int) {
                TYPE_DELETE -> cancelScheduledMessageAndRefresh(message.id, message.isMMS)
                TYPE_EDIT -> editScheduledMessage(message)
                TYPE_SEND -> {
                    extractAttachments(message)
                    sendNormalMessage(message.body, message.subscriptionId) {
                        cancelScheduledMessageAndRefresh(message.id, message.isMMS)
                    }
                }
            }
        }
    }

    private fun extractAttachments(message: Message) {
        val messageAttachment = message.attachment
        if (messageAttachment != null) {
            for (attachment in messageAttachment.attachments) {
                addAttachment(attachment.getUri())
            }
        }
    }

    private fun editScheduledMessage(message: Message) {
        scheduledMessage = message
        clearCurrentMessage()
        binding.messageHolder.threadTypeMessage.setText(message.body)
        extractAttachments(message)
        scheduledDateTime = DateTime(message.millis())
        showScheduleMessageDialog()
    }

    private fun cancelScheduledMessageAndRefresh(messageId: Long, isMMS: Boolean? = null) {
        ensureBackgroundThread {
            deleteScheduledMessage(messageId, isMMS)
            cancelScheduleSendPendingIntent(messageId)
            refreshMessages()
        }
    }

    private fun launchScheduleSendDialog(originalDateTime: DateTime? = null) {
        askForExactAlarmPermissionIfNeeded {
            ScheduleMessageDialog(this, originalDateTime) { newDateTime ->
                if (newDateTime != null) {
                    scheduledDateTime = newDateTime
                    showScheduleMessageDialog()
                }
            }
        }
    }

    private fun setupScheduleSendUi() = binding.messageHolder.apply {
        val textColor = getProperTextColor()
        scheduledMessageHolder.background.applyColorFilter(getProperPrimaryColor().darkenColor())
        scheduledMessageIcon.applyColorFilter(textColor)
        scheduledMessageButton.apply {
            setTextColor(textColor)
            setOnClickListener {
                launchScheduleSendDialog(scheduledDateTime)
            }
        }

        discardScheduledMessage.apply {
            applyColorFilter(textColor)
            setOnClickListener {
                hideScheduleSendUi()
                if (scheduledMessage != null) {
                    cancelScheduledMessageAndRefresh(scheduledMessage!!.id, scheduledMessage!!.isMMS)
                    scheduledMessage = null
                }
            }
        }
    }

    private fun showScheduleMessageDialog() {
        isScheduledMessage = true
        updateSendButtonDrawable()
        binding.messageHolder.scheduledMessageHolder.beVisible()

        val dateTime = scheduledDateTime
        val millis = dateTime.millis
        binding.messageHolder.scheduledMessageButton.text =
            if (dateTime.yearOfCentury().get() > DateTime.now().yearOfCentury().get()) {
                millis.formatDate(this)
            } else {
                val flags = FORMAT_SHOW_TIME or FORMAT_SHOW_DATE or FORMAT_NO_YEAR
                DateUtils.formatDateTime(this, millis, flags)
            }
    }

    private fun hideScheduleSendUi() {
        isScheduledMessage = false
        binding.messageHolder.scheduledMessageHolder.beGone()
        updateSendButtonDrawable()
    }

    private fun updateSendButtonDrawable() {
        val drawableResId = if (isScheduledMessage) {
            R.drawable.ic_schedule_send_vector
        } else {
            R.drawable.ic_send_vector
        }
        ResourcesCompat.getDrawable(resources, drawableResId, theme)?.apply {
            applyColorFilter(
                if (binding.messageHolder.threadSendMessage.isEnabled) Color.parseColor("#28C76F")
                else Color.parseColor("#94A3B8")
            )
            binding.messageHolder.threadSendMessage.setCompoundDrawablesWithIntrinsicBounds(
                null, this, null, null
            )
        }
    }

    private fun buildScheduledMessage(text: String, subscriptionId: Int, messageId: Long): Message {
        val threadId = if (messages.isEmpty()) messageId else threadId
        return Message(
            id = messageId,
            body = text,
            type = MESSAGE_TYPE_QUEUED,
            status = STATUS_NONE,
            participants = participants,
            date = (scheduledDateTime.millis / 1000).toInt(),
            read = false,
            threadId = threadId,
            isMMS = isMmsMessage(text),
            attachment = MessageAttachment(messageId, text, buildMessageAttachments(messageId)),
            senderPhoneNumber = "",
            senderName = "",
            senderPhotoUri = "",
            subscriptionId = subscriptionId,
            isScheduled = true
        )
    }

    private fun buildMessageAttachments(messageId: Long = -1L) = getAttachmentSelections()
        .map { Attachment(null, messageId, it.uri.toString(), it.mimetype, 0, 0, it.filename) }
        .toArrayList()

    private fun setupAttachmentPickerView() = binding.messageHolder.attachmentPicker.apply {
        // White tiles: use gray icons (old contrast-on-color logic made them white-on-white).
        val iconGray = ContextCompat.getColor(this@ThreadActivity, R.color.miui_secondary_text)
        arrayOf(
            choosePhotoIcon,
            chooseVideoIcon,
            takePhotoIcon,
            recordVideoIcon,
            recordAudioIcon,
            pickFileIcon,
            pickContactIcon,
            scheduleMessageIcon
        ).forEach { icon ->
            icon.background = null
            icon.applyColorFilter(iconGray)
        }

        val textColor = ContextCompat.getColor(this@ThreadActivity, R.color.miui_primary_text)
        arrayOf(
            choosePhotoText,
            chooseVideoText,
            takePhotoText,
            recordVideoText,
            recordAudioText,
            pickFileText,
            pickContactText,
            scheduleMessageText
        ).forEach { it.setTextColor(textColor) }

        choosePhoto.setOnClickListener {
            launchGetContentIntent(arrayOf("image/*"), PICK_PHOTO_INTENT)
        }
        chooseVideo.setOnClickListener {
            launchGetContentIntent(arrayOf("video/*"), PICK_VIDEO_INTENT)
        }
        takePhoto.setOnClickListener {
            launchCapturePhotoIntent()
        }
        recordVideo.setOnClickListener {
            launchCaptureVideoIntent()
        }
        recordAudio.setOnClickListener {
            launchCaptureAudioIntent()
        }
        pickFile.setOnClickListener {
            launchGetContentIntent(arrayOf("*/*"), PICK_DOCUMENT_INTENT)
        }
        pickContact.setOnClickListener {
            launchPickContactIntent()
        }
        scheduleMessage.setOnClickListener {
            if (isScheduledMessage) {
                launchScheduleSendDialog(scheduledDateTime)
            } else {
                launchScheduleSendDialog()
            }
        }
    }

    private fun showAttachmentPicker() {
        binding.messageHolder.attachmentPickerDivider.beGone()
        binding.messageHolder.attachmentPickerHolder.showWithAnimation()
        animateAttachmentButton(rotation = -135f)
    }

    private fun maybeSetupRecycleBinView() {
        if (isRecycleBin) {
            binding.messageHolder.root.beGone()
        }
    }

    private fun hideAttachmentPicker() {
        binding.messageHolder.attachmentPickerDivider.beGone()
        binding.messageHolder.attachmentPickerHolder.apply {
            beGone()
            updateLayoutParams<ConstraintLayout.LayoutParams> {
                height = config.keyboardHeight
            }
        }
        animateAttachmentButton(rotation = 0f)
    }

    private fun animateAttachmentButton(rotation: Float) {
        binding.messageHolder.threadAddAttachment.animate()
            .rotation(rotation)
            .setDuration(500L)
            .setInterpolator(OvershootInterpolator())
            .start()
    }

    private fun setupSwipeRefresh() {
        binding.threadSwipeRefresh.setOnRefreshListener {
            setupThread {
                binding.threadSwipeRefresh.isRefreshing = false
            }
        }
    }

    private fun getBottomBarColor() = Color.TRANSPARENT

    /**
     * Keep the composer above both the IME and OEM navigation areas.
     *
     * Some three-button navigation implementations expose the usable bottom inset through
     * tappable/system-gesture insets while reporting a zero navigation-bar inset.  Padding the
     * thread container also keeps the message list, short-code warning and composer constrained
     * to the same usable area instead of moving only the text field.
     */
    private var composerOffsetDp = 0
    private var composerPositionDialog: androidx.appcompat.app.AlertDialog? = null

    private fun setupComposerPositionShortcut() {
        val prefs = getSharedPreferences("thread_layout", MODE_PRIVATE)
        composerOffsetDp = prefs.getInt("composer_offset_dp", 0).coerceIn(0, 160)
        var taps = 0
        var lastTap = 0L
        val listener = View.OnClickListener {
            val now = android.os.SystemClock.elapsedRealtime()
            taps = if (now - lastTap <= 1500L) taps + 1 else 1
            lastTap = now
            if (taps >= 5) {
                taps = 0
                if (binding.messageHolder.root.isShown) showComposerPositionDialog()
            }
        }
        binding.threadTitleText.setOnClickListener(listener)
        binding.threadSubtitleText.setOnClickListener(listener)
        ViewCompat.requestApplyInsets(binding.threadCoordinator)
    }

    private fun showComposerPositionDialog() {
        if (composerPositionDialog?.isShowing == true) return
        val original = composerOffsetDp
        var saved = false
        val density = resources.displayMetrics.density
        val dialogContext = androidx.appcompat.view.ContextThemeWrapper(this, R.style.SmsComposerPositionDialogTheme)
        val layout = LinearLayout(dialogContext).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (20 * density).toInt()
            setPadding(padding, padding, padding, padding)
            setBackgroundColor(Color.WHITE)
        }
        layout.addView(android.widget.TextView(dialogContext).apply {
            text = "输入栏位置调整"
            textSize = 20f
            setTextColor(getColor(R.color.miui_primary_text))
            setTypeface(null, android.graphics.Typeface.BOLD)
        })
        val label = android.widget.TextView(dialogContext).apply {
            setTextColor(getColor(R.color.miui_primary_text))
            textSize = 14f
            setPadding(0, (14 * density).toInt(), 0, (12 * density).toInt())
        }
        layout.addView(label)
        fun update() {
            label.text = "额外上移：${composerOffsetDp} dp\n对所有短信会话生效；下移最多恢复到自动避让位置。"
            ViewCompat.requestApplyInsets(binding.threadCoordinator)
        }
        listOf("上移 +4 dp" to 4, "下移 −4 dp" to -4, "恢复默认" to 0).forEach { (title, step) ->
            layout.addView(android.widget.Button(dialogContext).apply {
                text = title
                isAllCaps = false
                setTextColor(getColor(R.color.miui_primary_text))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.rgb(248, 250, 252))
                    cornerRadius = 12 * density
                    setStroke((1 * density).toInt().coerceAtLeast(1), Color.rgb(225, 231, 237))
                }
                setOnClickListener {
                    composerOffsetDp = if (step == 0) 0 else (composerOffsetDp + step).coerceIn(0, 160)
                    update()
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (48 * density).toInt()).apply {
                bottomMargin = (10 * density).toInt()
            })
        }
        val actions = LinearLayout(dialogContext).apply {
            gravity = Gravity.END
            setPadding(0, (10 * density).toInt(), 0, 0)
        }
        val cancel = android.widget.TextView(dialogContext).apply {
            text = "取消"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.miui_primary_text))
        }
        val save = android.widget.TextView(dialogContext).apply {
            text = "保存"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(22, 150, 84))
                cornerRadius = 12 * density
            }
        }
        actions.addView(cancel, LinearLayout.LayoutParams((76 * density).toInt(), (44 * density).toInt()))
        actions.addView(save, LinearLayout.LayoutParams((88 * density).toInt(), (44 * density).toInt()))
        layout.addView(actions)
        update()
        val dialog = androidx.appcompat.app.AlertDialog.Builder(dialogContext)
            .setView(layout)
            .create()
        cancel.setOnClickListener { dialog.dismiss() }
        save.setOnClickListener {
            saved = true
            getSharedPreferences("thread_layout", MODE_PRIVATE).edit()
                .putInt("composer_offset_dp", composerOffsetDp).apply()
            dialog.dismiss()
        }
        composerPositionDialog = dialog
        dialog.setOnDismissListener {
            if (!saved) composerOffsetDp = original
            ViewCompat.requestApplyInsets(binding.threadCoordinator)
            composerPositionDialog = null
        }
        dialog.show()
    }

    private fun setupThreadBottomInsets() {
        val start = binding.threadHolder.paddingStart
        val top = binding.threadHolder.paddingTop
        val end = binding.threadHolder.paddingEnd
        val bottom = binding.threadHolder.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.threadCoordinator) { _, insets ->
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            val resolvedBottom = resolveThreadBottomInset(
                navigationBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom,
                tappableBottom = insets.getInsets(WindowInsetsCompat.Type.tappableElement()).bottom,
                gestureBottom = insets.getInsets(WindowInsetsCompat.Type.systemGestures()).bottom,
                imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom,
                imeVisible = imeVisible,
            )
            binding.threadHolder.setPaddingRelative(start, top, end, bottom + resolvedBottom + (composerOffsetDp * resources.displayMetrics.density).toInt())
            insets
        }
        ViewCompat.requestApplyInsets(binding.threadCoordinator)
    }

    fun setupMessagingEdgeToEdge() {
        ViewCompat.setOnApplyWindowInsetsListener(
            binding.messageHolder.threadTypeMessage
        ) { view, insets ->
            val type = WindowInsetsCompat.Type.ime()
            val isKeyboardVisible = insets.isVisible(type)
            if (isKeyboardVisible) {
                val keyboardHeight = insets.getInsets(type).bottom
                val bottomBarHeight = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom

                // check keyboard height just to be sure, 150 seems like a good middle ground between ime and navigation bar
                config.keyboardHeight = if (keyboardHeight > 150) {
                    keyboardHeight - bottomBarHeight
                } else {
                    getDefaultKeyboardHeight()
                }
                hideAttachmentPicker()
            } else if (isAttachmentPickerVisible) {
                showAttachmentPicker()
            }

            insets
        }
    }

    companion object {
        private const val TYPE_EDIT = 14
        private const val TYPE_SEND = 15
        private const val TYPE_DELETE = 16
        private const val MIN_DATE_TIME_DIFF_SECS = 300
        private const val SCROLL_TO_BOTTOM_FAB_LIMIT = 20
        private const val PREFETCH_THRESHOLD = 45
    }
}
