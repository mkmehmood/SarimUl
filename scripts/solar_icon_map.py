"""Material icon name -> Solar Icon Set name, drawn in one of two styles (see STYLE).

Feature, navigation and status icons use Solar "bold-duotone" (a solid shape with a softer tone behind it). Small
utility glyphs (arrows, chevrons, plain add/check/close, search, refresh ...) use Solar "linear", because the soft tone
makes tiny glyphs look faint. A name in LINEAR gets the line style; everything else is bold-duotone.
Direction-sensitive icons are listed in MIRROR and flip in right-to-left layouts.
"""
SOLAR = {
'AccountBalanceWallet':'wallet','AccountTree':'structure','Add':'add','AlternateEmail':'mention-circle','ArrowBack':'arrow-left',
'ArrowDownward':'arrow-down','ArrowDropDown':'alt-arrow-down','ArrowDropUp':'alt-arrow-up','ArrowForward':'arrow-right','ArrowUpward':'arrow-up',
'Backup':'cloud-upload','Badge':'user-id','Block':'forbidden-circle','Build':'wrench','Calculate':'calculator',
'CalendarMonth':'calendar','Cameraswitch':'camera-rotate','Category':'widget','Check':'check','CheckCircle':'check-circle',
'ChevronRight':'alt-arrow-right','Close':'close','CloudOff':'cloud-off','CompareArrows':'transfer-horizontal','ContentCopy':'copy',
'CurrencyExchange':'repeat','Dashboard':'chart-square','DateRange':'calendar-date','Delete':'trash-bin-trash','DeleteForever':'trash-bin-2',
'DeleteOutline':'trash-bin-minimalistic','DeleteSweep':'trash-bin-minimalistic-2','Description':'document-text','Edit':'pen-new-square','Email':'letter',
'ErrorOutline':'danger-circle','ExpandLess':'alt-arrow-up','ExpandMore':'alt-arrow-down','FactCheck':'clipboard-check','Factory':'factory',
'Fingerprint':'fingerprint','FitScreen':'maximize-square','FlashOff':'flashlight-off','FlashOn':'flashlight-on','FolderOpen':'folder-open',
'GridOff':'stop','GridOn':'widget-4','HelpOutline':'question-circle','History':'history','Inbox':'inbox',
'Info':'info-circle','Inventory2':'box','KeyboardArrowDown':'alt-arrow-down','KeyboardArrowLeft':'alt-arrow-left','KeyboardArrowRight':'alt-arrow-right',
'KeyboardArrowUp':'alt-arrow-up','Link':'link-round','Lock':'lock','LockReset':'lock-keyhole-unlocked','Logout':'logout-2',
'ManageAccounts':'user-cog','MenuBook':'book','MoreVert':'menu-dots-vertical','MyLocation':'gps','OpenInNew':'square-arrow-right-up',
'Palette':'pallete-2','PersonAdd':'user-plus','PhotoCamera':'camera','PhotoLibrary':'gallery','PictureAsPdf':'file-text',
'PointOfSale':'cart-large','PrecisionManufacturing':'cpu','ReceiptLong':'bill-list','Refresh':'refresh','Remove':'minus',
'Scale':'scale','Security':'shield-warning','Schedule':'clock-circle','Science':'flask','Search':'magnifer','Settings':'settings',
'Share':'share','Storage':'server','Storefront':'shop','SubdirectoryArrowRight':'arrow-right-down','SwapHoriz':'transfer-horizontal',
'SwapVert':'transfer-vertical','Sync':'restart','TrendingUp':'graph-up','Tune':'tuning-2','Verified':'shield-check',
'Vibration':'smartphone-vibration','Visibility':'eye','VisibilityOff':'eye-closed','VpnKey':'key','Warning':'danger-triangle','WarningAmber':'danger-triangle',
}
LINEAR = {
'Add','ArrowBack','ArrowDownward','ArrowDropDown','ArrowDropUp','ArrowForward','ArrowUpward','Check','ChevronRight','Close',
'CompareArrows','ExpandLess','ExpandMore','FitScreen','GridOff','GridOn','KeyboardArrowDown','KeyboardArrowLeft','KeyboardArrowRight',
'KeyboardArrowUp','MoreVert','OpenInNew','Refresh','Remove','Search','SubdirectoryArrowRight','Sync','SwapVert','TrendingUp','Tune',
'Visibility','VisibilityOff',
}
MIRROR = {'ArrowBack','ArrowForward','ChevronRight','KeyboardArrowLeft','KeyboardArrowRight','Logout','OpenInNew','ReceiptLong','SubdirectoryArrowRight'}
def style(name): return 'linear' if name in LINEAR else 'bold-duotone'
