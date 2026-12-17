"""Material icon name -> Solar Icon Set name. Every icon is drawn in Solar's *linear* style: pure outlines, no filled
shapes and no soft second tone. DUOTONE (empty by default) can pull individual icons back to bold duotone, and
STROKE_SCALE thickens or thins every line (1.0 is Solar's native 1.5 on its 24-unit grid; 1.33 is 2.0).
Direction-sensitive icons are listed in MIRROR and flip in right-to-left layouts.
"""
SOLAR = {
'AccountBalanceWallet':'wallet','AccountTree':'structure','Add':'add','AlternateEmail':'mention-circle','ArrowBack':'arrow-left',
'ArrowDownward':'arrow-down','ArrowDropDown':'alt-arrow-down','ArrowDropUp':'alt-arrow-up','ArrowForward':'arrow-right','ArrowUpward':'arrow-up',
'Backup':'cloud-upload','Badge':'user-id','Block':'forbidden-circle','Calculate':'calculator',
'CalendarMonth':'calendar','Cameraswitch':'camera-rotate','Category':'widget','Check':'check','CheckCircle':'check-circle',
'ChevronRight':'alt-arrow-right','Close':'close','CloudOff':'cloud-off','CompareArrows':'transfer-horizontal','ContentCopy':'copy',
'CurrencyExchange':'repeat','DateRange':'calendar-date','Delete':'trash-bin-trash','DeleteForever':'trash-bin-2',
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
'AccountBalance':'bank','AccountCircle':'user-circle','AddBusiness':'shop-2','Analytics':'diagram-up','AutoFixHigh':'magic-stick-3','BarChart':'chart-2','ContactPhone':'phone-calling-rounded','Download':'download-minimalistic','EmojiEvents':'cup-star','EventRepeat':'calendar-mark','ExitToApp':'logout-2','FormatListBulleted':'list','Groups':'users-group-rounded','HistoryToggleOff':'history-2','InstallMobile':'import','LinkOff':'link-broken','LocalShipping':'delivery','LockClock':'lock-keyhole','Login':'login-2','Map':'map','MergeType':'git-merge','Payments':'wallet-money','Percent':'percent','PersonOff':'user-block','PersonOutline':'user','PieChart':'pie-chart-2','PlayArrow':'play','PlayCircleOutline':'play-circle','Restore':'refresh-circle','RestoreFromTrash':'archive-up','Save':'diskette','Schema':'branching-paths-up','Sensors':'radar','ShoppingCart':'cart','ShowChart':'graph-new','Speed':'speedometer-max','Store':'shop-2','SupervisorAccount':'users-group-two-rounded','SystemUpdate':'download-square','Tag':'tag','TrendingDown':'graph-down','VerifiedUser':'shield-user','VolumeUp':'volume-loud','Warehouse':'garage',
'Vibration':'smartphone-vibration','Visibility':'eye','VisibilityOff':'eye-closed','VpnKey':'key','Warning':'danger-triangle','WarningAmber':'danger-triangle',
}
DUOTONE = set()
# Icons whose linear glyph cannot be expressed as a plain vector (clip paths) use another Solar style instead.
STYLE_OVERRIDE = {}
STROKE_SCALE = 1.0
MIRROR = {'ArrowBack', 'ArrowForward', 'CompareArrows', 'ExitToApp', 'FactCheck', 'FormatListBulleted', 'HelpOutline', 'KeyboardArrowLeft', 'KeyboardArrowRight', 'Login', 'Logout', 'MenuBook', 'OpenInNew', 'ChevronRight', 'ReceiptLong', 'SubdirectoryArrowRight'}
def style(name): return STYLE_OVERRIDE.get(name) or ('bold-duotone' if name in DUOTONE else 'linear')
