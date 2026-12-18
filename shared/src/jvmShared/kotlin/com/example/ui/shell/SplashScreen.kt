package com.example.ui.shell

import com.example.ui.theme.SplashTimeColors
import com.example.util.SplashQuotes
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.example.ui.components.SarimPlatformUiHooks
import com.example.ui.theme.PlayfairDisplayFontFamily
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.PlusJakartaFontFamily
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val SPLASH_QUOTES: List<Pair<String, String>> = listOf(
  "The details are not the details. They make the design." to "Charles Eames",
  "Perfection is achieved not when there is nothing more to add, but when there is nothing left to take away." to "Antoine de Saint-Exupéry",
  "Price is what you pay. Value is what you get." to "Warren Buffett",
  "It is not the strongest of the species that survives, but the one most adaptable to change." to "Leon C. Megginson",
  "An investment in knowledge pays the best interest." to "Benjamin Franklin",
  "What gets measured gets managed." to "Peter Drucker",
  "The purpose of a business is to create a customer who creates customers." to "Shiv Singh",
  "Simplicity is the ultimate sophistication." to "Leonardo da Vinci",
  "Opportunities don't happen. You create them." to "Chris Grosser",
  "The best way to predict the future is to create it." to "Peter Drucker",
  "Chase the vision, not the money. The money will end up following you." to "Tony Hsieh",
  "Build something 100 people love, not something 1 million people kind of like." to "Brian Chesky",
  "Excellence is not an act but a habit." to "Will Durant",
  "Your most unhappy customers are your greatest source of learning." to "Bill Gates",
  "Well done is better than well said." to "Benjamin Franklin",
  "Honesty is the first chapter in the book of wisdom." to "Thomas Jefferson",
  "It takes twenty years to build a reputation and five minutes to ruin it." to "Warren Buffett",
  "Do not save what is left after spending; spend what is left after saving." to "Warren Buffett",
  "Be fearful when others are greedy, and greedy when others are fearful." to "Warren Buffett",
  "Risk comes from not knowing what you are doing." to "Warren Buffett",
  "A penny saved is a penny earned." to "Benjamin Franklin",
  "Beware of little expenses; a small leak will sink a great ship." to "Benjamin Franklin",
  "The best advertisement is a satisfied customer." to "Philip Kotler",
  "Efficiency is doing things right; effectiveness is doing the right things." to "Peter Drucker",
  "Quality means doing it right when no one is looking." to "Henry Ford",
  "Coming together is a beginning; keeping together is progress; working together is success." to "Henry Ford",
  "Whether you think you can or you think you can't, you're right." to "Henry Ford",
  "Genius is one percent inspiration and ninety-nine percent perspiration." to "Thomas Edison",
  "There is no substitute for hard work." to "Thomas Edison",
  "Success is the sum of small efforts, repeated day in and day out." to "Robert Collier",
  "Small deeds done are better than great deeds planned." to "Peter Marshall",
  "Start where you are. Use what you have. Do what you can." to "Arthur Ashe",
  "The only way to do great work is to love what you do." to "Steve Jobs",
  "Trust is the glue of life." to "Stephen Covey",
  "Customers don't expect you to be perfect. They expect you to fix things when they go wrong." to "Donald Porter",
  "A journey of a thousand miles begins with a single step." to "Lao Tzu",
  "Do the difficult things while they are easy and the great things while they are small." to "Lao Tzu",
  "Knowing is not enough; we must apply." to "Johann Wolfgang von Goethe",
  "It always seems impossible until it is done." to "Nelson Mandela",
  "Courage is not the absence of fear, but the triumph over it." to "Nelson Mandela",
  "Discipline is the bridge between goals and accomplishment." to "Jim Rohn",
  "Nothing will work unless you do." to "Maya Angelou",
  "Make each day your masterpiece." to "John Wooden",
  "Quality is never an accident; it is always the result of intelligent effort." to "John Ruskin",
  "Little by little, one travels far." to "J.R.R. Tolkien",
  "Slow and steady wins the race." to "Aesop",
  "No act of kindness, no matter how small, is ever wasted." to "Aesop",
  "Well begun is half done." to "Aristotle",
  "The best time to plant a tree was twenty years ago. The second best time is now." to "Chinese Proverb",
  "If you want to go fast, go alone. If you want to go far, go together." to "African Proverb",
  "Fall seven times, stand up eight." to "Japanese Proverb",
  "Never let the fear of striking out keep you from playing the game." to "Babe Ruth",
  "The expert in anything was once a beginner." to "Helen Hayes",
  "A smooth sea never made a skilled sailor." to "Franklin D. Roosevelt",
  "Do what you can, with what you have, where you are." to "Theodore Roosevelt",
  "Change your thoughts and you change your world." to "Norman Vincent Peale",
  "Whoever is happy will make others happy too." to "Anne Frank",
  "He who has a why to live can bear almost any how." to "Friedrich Nietzsche",
  "Innovation distinguishes between a leader and a follower." to "Steve Jobs",
  "The way to get started is to quit talking and begin doing." to "Walt Disney",
)

private class SplashInk(
  val bg: Color,
  val text: Color,
  val muted: Color,
  val track: Color,
  val ink: Color,
  val soft: Color,
)

/** The splash wears the app's own palette, so it stays in step with the theme (and the brighter colours). */
private fun splashInkFor(p: com.example.ui.theme.SarimPalette) = SplashInk(
  bg = p.background,
  text = p.textPrimary,
  muted = p.textMuted,
  track = p.textPrimary.copy(alpha = if (p.isDark) 0.28f else 0.24f),
  ink = p.green,
  soft = p.green.copy(alpha = if (p.isDark) 0.16f else 0.14f),
)

private const val SPLASH_HOLD_MS = 2800L
private const val SPLASH_FADE_MS = 550

private class SplashPeriod(val g1: Color, val g2: Color, val dot: Color)

private fun splashPeriodFor(h: Float): SplashPeriod = when {
  // The web splash's own colours (index.html `P`): night indigo, dawn gold, day emerald, dusk orange.
  h < 5f -> SplashPeriod(SplashTimeColors.NightGlow, SplashTimeColors.EmeraldWash, SplashTimeColors.Moon) // Night
  h < 8f -> SplashPeriod(SplashTimeColors.DawnGlow, SplashTimeColors.DawnWash, SplashTimeColors.Sun) // Dawn
  h < 16f -> SplashPeriod(SplashTimeColors.DayGlow, SplashTimeColors.DayWash, SplashTimeColors.Sun) // Day
  h < 18f -> SplashPeriod(SplashTimeColors.DuskGlow, SplashTimeColors.DuskWash, SplashTimeColors.DuskSun) // Dusk
  else -> SplashPeriod(SplashTimeColors.NightGlow, SplashTimeColors.EmeraldWash, SplashTimeColors.Moon) // Evening
}

/**
 * Shared multiplatform Splash screen. When [locked] (fingerprint lock on) the same screen stays up
 * and the platform's unlock controller (e.g. Android BiometricPrompt) runs over it; [onUnlocked]
 * runs after a successful unlock.
 */
@Composable
fun SplashScreen(
  onFinished: () -> Unit,
  locked: Boolean = false,
  onUnlocked: () -> Unit = {},
) {
  val palette = LocalSarimPalette.current
  val ink = remember(palette) { splashInkFor(palette) }
  var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
  // Web: the next saved quote, else a built-in one; the pool is topped up a few seconds in.
  val selectedQuote = remember { SplashQuotes.next(SarimPlatformUiHooks.splashQuoteStore, SPLASH_QUOTES) }
  LaunchedEffect(Unit) {
    delay(4_000L)
    SplashQuotes.refillIfLow(SarimPlatformUiHooks.splashQuoteStore)
  }

  var fading by remember { mutableStateOf(false) }
  val fadeAlpha by animateFloatAsState(if (fading) 0f else 1f, tween(SPLASH_FADE_MS), label = "splashFade")
  LaunchedEffect(locked) {
    if (!locked) {
      delay(SPLASH_HOLD_MS)
      fading = true
      delay(SPLASH_FADE_MS + 30L)
      onFinished()
    }
  }

  val triggerUnlock = SarimPlatformUiHooks.rememberSplashUnlockController(locked, onUnlocked)

  LaunchedEffect(Unit) {
    while (true) {
      delay(1000)
      now = System.currentTimeMillis()
    }
  }

  val cal = remember(now) { Calendar.getInstance().apply { timeInMillis = now } }
  val hr = cal.get(Calendar.HOUR_OF_DAY)
  val mn = cal.get(Calendar.MINUTE)
  val hourFrac = hr + mn / 60f
  val isDay = hourFrac >= 6f && hourFrac < 18f
  val dialProgress = if (isDay) (hourFrac - 6f) / 12f else ((hourFrac - 18f + 24f) % 24f) / 12f
  val period = splashPeriodFor(hourFrac)

  val greeting = when {
    hourFrac < 5f -> "EARLY HOURS"
    hourFrac < 12f -> "GOOD MORNING"
    hourFrac < 17f -> "GOOD AFTERNOON"
    else -> "GOOD EVENING"
  }
  val clockDigits = remember(now) {
    val dispHr = ((hr + 11) % 12) + 1
    "$dispHr:${mn.toString().padStart(2, '0')}"
  }
  val amPm = if (hr < 12) "AM" else "PM"
  val dateStr = remember(now) {
    val dayFmt = SimpleDateFormat("EEEE", Locale.US).format(Date(now))
    val monthFmt = SimpleDateFormat("d MMMM", Locale.US).format(Date(now))
    "$dayFmt · $monthFmt".uppercase(Locale.US)
  }

  val blink by rememberInfiniteTransition(label = "splashBlink").animateFloat(
    initialValue = 1f,
    targetValue = 0.35f,
    animationSpec = infiniteRepeatable(tween(700, easing = FastOutSlowInEasing), RepeatMode.Reverse),
    label = "splashBlinkAlpha",
  )
  val textMeasurer = rememberTextMeasurer()

  BoxWithConstraints(
    modifier = Modifier
      .fillMaxSize()
      .alpha(if (locked) 1f else fadeAlpha)
      .background(ink.bg)
      .clickable {
        if (locked) triggerUnlock() else onFinished()
      },
  ) {
    val sw = maxWidth
    val sh = maxHeight
    val wide = sw >= 900.dp && sh >= 760.dp
    val dialW: Dp = if (wide) 420.dp else minOf(352.dp, sw * 0.92f)
    val clockSize = when {
      wide -> 59.2.sp
      sh <= 700.dp -> 36.8.sp
      else -> 49.6.sp
    }
    val brandSize = if (wide) 28.sp else 24.sp
    val brandGap = if (sh <= 700.dp && !wide) 18.dp else 46.dp
    val quoteSize = when {
      wide -> 20.8.sp
      sh <= 780.dp -> 16.64.sp
      else -> 18.24.sp
    }
    val quoteMaxW: Dp = if (wide) 460.dp else minOf(320.dp, sw * 0.86f)

    // .splash-glow: 520px (max 130vw) soft radial wash, centred 14% above the middle
    Canvas(modifier = Modifier.fillMaxSize()) {
      val d = minOf(520.dp.toPx(), size.width * 1.3f)
      val c = Offset(size.width / 2f, size.height / 2f - 0.22f * d)
      val r = 0.7658f * d
      drawCircle(
        brush = Brush.radialGradient(
          0f to period.g1,
          0.38f to period.g2,
          0.68f to Color.Transparent,
          center = c,
          radius = r,
        ),
        center = c,
        radius = r,
      )
    }

    Column(
      modifier = Modifier
        .fillMaxSize()
        .systemBarsPadding()
        .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 72.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center,
    ) {
      // ---- .splash-dial (300 x 160 viewBox) ----
      Box(modifier = Modifier.width(dialW).aspectRatio(300f / 160f)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
          val s = size.width / 300f
          fun pt(x: Float, y: Float) = Offset(x * s, y * s)

          for (k in 0..12) {
            val an = PI * k / 12.0
            val lg = k % 6 == 0
            val r1 = if (lg) 130f else 131f
            val r2 = if (lg) 141f else 136f
            drawLine(
              color = ink.track,
              start = pt(150f - (r1 * cos(an)).toFloat(), 150f - (r1 * sin(an)).toFloat()),
              end = pt(150f - (r2 * cos(an)).toFloat(), 150f - (r2 * sin(an)).toFloat()),
              strokeWidth = (if (lg) 1.8f else 1f) * s,
              cap = StrokeCap.Round,
            )
          }

          val arcTopLeft = pt(26f, 26f)
          val arcSize = Size(248f * s, 248f * s)
          val unit = (PI * 124.0).toFloat() / 100f
          drawArc(
            color = ink.track,
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = Stroke(width = 1.4f * s, pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.45f * unit * s, 1.35f * unit * s), 0f)),
          )
          drawArc(
            color = ink.ink,
            startAngle = 180f,
            sweepAngle = (180f * dialProgress).coerceAtLeast(0.4f),
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = Stroke(width = 3f * s, cap = StrokeCap.Round),
          )

          val f = dialProgress.toDouble()
          val orb = pt(150f - (124.0 * cos(PI * f)).toFloat(), 150f - (124.0 * sin(PI * f)).toFloat())
          drawCircle(
            brush = Brush.radialGradient(listOf(period.dot.copy(alpha = 0.55f), period.dot.copy(alpha = 0f)), center = orb, radius = 22f * s),
            center = orb,
            radius = 22f * s,
          )
          if (isDay) {
            drawCircle(color = period.dot, radius = 9.5f * s, center = orb)
            drawCircle(color = ink.bg, radius = 9.5f * s, center = orb, style = Stroke(width = 2.5f * s))
          } else {
            val full = Path().apply { addOval(Rect(center = orb, radius = 9.5f * s)) }
            val cut = Path().apply { addOval(Rect(center = orb + Offset(4f * s, -3f * s), radius = 7.5f * s)) }
            drawPath(Path.combine(PathOperation.Difference, full, cut), color = SplashTimeColors.Moon)
          }

          val labelStyle = TextStyle(
            fontFamily = PlusJakartaFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = (7.5f * s).toSp(),
            letterSpacing = (1.5f * s).toSp(),
          )
          listOf(26f to (if (isDay) "6 AM" else "6 PM"), 274f to (if (isDay) "6 PM" else "6 AM")).forEach { (x, label) ->
            val m = textMeasurer.measure(label, labelStyle)
            drawText(m, color = ink.muted, topLeft = Offset(x * s - m.size.width / 2f, 158f * s - m.firstBaseline))
          }
        }

        Column(
          modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 2.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Text(
            text = greeting,
            color = ink.ink,
            fontFamily = PlusJakartaFontFamily,
            fontSize = 10.24.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.66.sp,
          )
          Row(modifier = Modifier.padding(top = 4.dp)) {
            Text(
              text = clockDigits,
              color = ink.text,
              fontFamily = PlayfairDisplayFontFamily,
              fontWeight = FontWeight.SemiBold,
              fontSize = clockSize,
              lineHeight = clockSize * 1.05f,
              letterSpacing = 0.02.em,
              modifier = Modifier.alignByBaseline(),
            )
            Text(
              text = amPm,
              color = ink.muted,
              fontFamily = PlayfairDisplayFontFamily,
              fontWeight = FontWeight.SemiBold,
              fontSize = 14.4.sp,
              letterSpacing = 0.14.em,
              modifier = Modifier.padding(start = 6.dp).alignByBaseline(),
            )
          }
          Text(
            text = dateStr,
            color = ink.muted,
            fontFamily = PlusJakartaFontFamily,
            fontSize = 11.2.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.16.em,
            modifier = Modifier.padding(top = 6.dp),
          )
        }
      }

      Spacer(Modifier.height(brandGap))
      Text(
        text = "GULL AND ZUBAIR",
        color = ink.text,
        fontFamily = PlayfairDisplayFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = brandSize,
        letterSpacing = 0.1.em,
        textAlign = TextAlign.Center,
      )
      Text(
        text = "NASWAR DEALERS",
        color = ink.ink,
        fontFamily = PlusJakartaFontFamily,
        fontSize = 11.2.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.34.em,
        modifier = Modifier.padding(top = 8.dp),
      )

      Box(
        modifier = Modifier.padding(top = 24.dp, bottom = 22.dp).width(150.dp).height(6.dp + 10.dp),
        contentAlignment = Alignment.Center,
      ) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(Brush.horizontalGradient(listOf(Color.Transparent, ink.track, Color.Transparent))),
        )
        Box(modifier = Modifier.size(16.dp).clip(CircleShape).background(ink.soft), contentAlignment = Alignment.Center) {
          Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(ink.ink))
        }
      }

      Text(
        text = "\"${selectedQuote.first}\"",
        color = ink.text,
        fontFamily = PlayfairDisplayFontFamily,
        fontStyle = FontStyle.Italic,
        fontWeight = FontWeight.Medium,
        fontSize = quoteSize,
        lineHeight = quoteSize * 1.55f,
        textAlign = TextAlign.Center,
        modifier = Modifier.widthIn(max = quoteMaxW),
      )
      Text(
        text = "— ${selectedQuote.second.uppercase(Locale.US)}",
        color = ink.muted,
        fontFamily = PlusJakartaFontFamily,
        fontSize = 10.88.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.16.em,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = 12.dp),
      )
    }

    Row(
      modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 36.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Box(modifier = Modifier.size(14.dp).alpha(blink).clip(CircleShape).background(ink.soft), contentAlignment = Alignment.Center) {
        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(ink.ink))
      }
      Text(
        text = "PREPARING YOUR DAY",
        color = ink.muted,
        fontFamily = PlusJakartaFontFamily,
        fontSize = 9.92.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.24.em,
      )
    }
  }
}
