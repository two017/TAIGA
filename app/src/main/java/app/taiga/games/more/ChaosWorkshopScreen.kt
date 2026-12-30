package app.taiga

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.launch
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.taiga.chaos.engine.Body
import app.taiga.chaos.engine.ChaosRuleset
import app.taiga.chaos.engine.DT
import app.taiga.chaos.engine.GRAVITY
import app.taiga.chaos.engine.GRAVITY_MAGNITUDE
import app.taiga.chaos.engine.Material
import app.taiga.chaos.engine.PhysicsSnapshot
import app.taiga.chaos.engine.PhysicsWorld
import app.taiga.chaos.engine.Rotation
import app.taiga.chaos.engine.Shape
import app.taiga.chaos.engine.StepResult
import app.taiga.chaos.engine.V_MAX
import app.taiga.chaos.engine.Vec2
import app.taiga.chaos.engine.WorldStatus
import app.taiga.chaos.scenario.SCENARIO_SCHEMA_VERSION
import app.taiga.chaos.scenario.Scenario
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

internal enum class ChaosPreset(val label: String) {
    DOMINO("DOMINO"),
    HOPPER("HOPPER"),
    STACK("STACK"),
    SANDBOX("LAB"),
}

internal enum class ChaosTool(val label: String) {
    ORB("ORB"),
    HEAVY("HEAVY"),
    CRATE("CRATE"),
    PLANK("PLANK"),
}

private const val ARENA_HALF_W = 4.0
private const val ARENA_HEIGHT = 10.5
private const val MAX_DYNAMIC_BODIES = 32
private const val MAX_FLING_SPEED = 15.0

internal val CHAOS_SANDBOX_RULESET = ChaosRuleset(
    velocityIterations = 12,
    positionIterations = 8,
    maxCorrectionPerContactPerIteration = 0.025,
    maxCorrectionPerBodyPerTick = 0.06,
    maxResidualPenetration = 0.015,
)

private fun rotDeg(deg: Double): Rotation {
    val rad = Math.toRadians(deg)
    return Rotation.fromVector(cos(rad), sin(rad))
}

/** Static walled arena tiled from boxes well within R_CORNER_MAX = 2.0. */
private fun buildArenaBounds(): List<Body> {
    val wallMat = Material(restitution = 0.45, friction = 0.45)
    val bodies = mutableListOf<Body>()
    var id = 1
    // Floor tiles: hx=1.0, hy=0.25 -> cornerRadius ~ 1.03 <= 2.0
    for (x in listOf(-3.0, -1.0, 1.0, 3.0)) {
        bodies += Body.static(id++, Shape.Box(1.0, 0.25), wallMat, Vec2(x, -0.25))
    }
    // Ceiling tiles
    for (x in listOf(-3.0, -1.0, 1.0, 3.0)) {
        bodies += Body.static(id++, Shape.Box(1.0, 0.25), wallMat, Vec2(x, ARENA_HEIGHT + 0.25))
    }
    // Left & right walls: hx=0.25, hy=1.5 -> cornerRadius ~ 1.52 <= 2.0
    for (y in listOf(1.5, 4.5, 7.5, 9.5)) {
        bodies += Body.static(id++, Shape.Box(0.25, 1.5), wallMat, Vec2(-ARENA_HALF_W - 0.25, y))
        bodies += Body.static(id++, Shape.Box(0.25, 1.5), wallMat, Vec2(ARENA_HALF_W + 0.25, y))
    }
    return bodies
}

internal fun buildChaosScenario(preset: ChaosPreset): Scenario {
    val bodies = buildArenaBounds().toMutableList()
    var nextId = 100
    val rampMat = Material(restitution = 0.35, friction = 0.30)
    val crateMat = Material(restitution = 0.22, friction = 0.55)
    val rubberMat = Material(restitution = 0.82, friction = 0.25)
    val steelMat = Material(restitution = 0.50, friction = 0.30)

    when (preset) {
        ChaosPreset.DOMINO -> {
            // Angled launch ramp on upper-left
            bodies += Body.static(nextId++, Shape.Box(1.55, 0.14), rampMat, Vec2(-2.1, 6.2), rotDeg(-22.0))
            // Rolling heavy striker ball (clears ramp top by > 0.25m)
            bodies += Body.dynamic(
                id = nextId++,
                shape = Shape.Circle(0.40),
                material = steelMat,
                mass = 4.0,
                position = Vec2(-3.2, 7.45),
                velocity = Vec2(2.4, 0.0),
            )
            // 5 standing dominoes spaced cleanly with no floor-seam or target overlap
            val dominoXs = listOf(-1.10, -0.30, 0.50, 1.30, 2.25)
            for (dx in dominoXs) {
                bodies += Body.dynamic(
                    id = nextId++,
                    shape = Shape.Box(0.14, 0.85),
                    material = crateMat,
                    mass = 1.1,
                    position = Vec2(dx, 0.86),
                )
            }
            // Target bouncy orbs waiting at far right (> 0.50m clearance from last domino)
            bodies += Body.dynamic(nextId++, Shape.Circle(0.32), rubberMat, 0.9, Vec2(3.25, 0.40))
            bodies += Body.dynamic(nextId++, Shape.Circle(0.28), rubberMat, 0.7, Vec2(3.25, 1.20))
        }

        ChaosPreset.HOPPER -> {
            // Zig-zag static deflectors
            bodies += Body.static(nextId++, Shape.Box(1.40, 0.12), rampMat, Vec2(-1.8, 7.2), rotDeg(-22.0))
            bodies += Body.static(nextId++, Shape.Box(1.40, 0.12), rampMat, Vec2(1.8, 5.0), rotDeg(22.0))
            bodies += Body.static(nextId++, Shape.Box(1.40, 0.12), rampMat, Vec2(-1.6, 2.8), rotDeg(-18.0))
            // Mixed orbs & tumbling crates dropping from top with clean clearance
            bodies += Body.dynamic(nextId++, Shape.Circle(0.32), rubberMat, 1.0, Vec2(-2.5, 9.2), Vec2(0.8, 0.0))
            bodies += Body.dynamic(nextId++, Shape.Circle(0.28), rubberMat, 0.8, Vec2(-1.2, 9.5), Vec2(-0.3, 0.0))
            bodies += Body.dynamic(nextId++, Shape.Box(0.32, 0.32), crateMat, 1.4, Vec2(1.7, 8.8), Vec2(-1.0, 0.0), rotDeg(18.0), 2.5)
            bodies += Body.dynamic(nextId++, Shape.Circle(0.36), steelMat, 2.8, Vec2(0.3, 8.3), Vec2(0.9, -0.4))
            bodies += Body.dynamic(nextId++, Shape.Box(0.50, 0.16), crateMat, 1.2, Vec2(1.9, 6.7), Vec2(-0.5, 0.0), rotDeg(-10.0), -2.0)
        }

        ChaosPreset.STACK -> {
            // 3-row pyramid of crates on the right
            val size = 0.36
            val baseX = 0.85
            for (row in 0..2) {
                val cols = 3 - row
                val startX = baseX + row * 0.40
                val y = size + 0.01 + row * (size * 2.0 + 0.02)
                for (c in 0 until cols) {
                    bodies += Body.dynamic(
                        id = nextId++,
                        shape = Shape.Box(size, size),
                        material = crateMat,
                        mass = 1.2,
                        position = Vec2(startX + c * 0.80, y),
                    )
                }
            }
            // Heavy striker aimed straight into the pyramid
            bodies += Body.dynamic(
                id = nextId++,
                shape = Shape.Circle(0.42),
                material = steelMat,
                mass = 3.8,
                position = Vec2(-2.8, 1.55),
                velocity = Vec2(7.2, 1.6),
            )
        }

        ChaosPreset.SANDBOX -> {
            bodies += Body.static(nextId++, Shape.Box(1.30, 0.14), rampMat, Vec2(0.0, 3.6), rotDeg(12.0))
            bodies += Body.dynamic(nextId++, Shape.Circle(0.38), rubberMat, 1.2, Vec2(-1.4, 7.2), Vec2(1.8, 0.0))
            bodies += Body.dynamic(nextId++, Shape.Box(0.40, 0.40), crateMat, 1.8, Vec2(1.5, 6.8), Vec2(-1.4, 0.0), rotDeg(20.0), 2.0)
            bodies += Body.dynamic(nextId++, Shape.Box(0.80, 0.16), crateMat, 1.5, Vec2(0.0, 5.4), Vec2.ZERO, rotDeg(-10.0), -1.0)
        }
    }

    return Scenario(
        schemaVersion = SCENARIO_SCHEMA_VERSION,
        engineVersion = CHAOS_SANDBOX_RULESET.engineVersion,
        fixedDt = DT,
        gravity = GRAVITY,
        bodies = bodies,
        ruleset = CHAOS_SANDBOX_RULESET,
    )
}

private fun makeSpawnBody(tool: ChaosTool, id: Int, pos: Vec2, vel: Vec2): Body {
    val speed = hypot(vel.x, vel.y)
    val clampedVel = if (speed > MAX_FLING_SPEED && speed > 0.0) {
        val k = MAX_FLING_SPEED / speed
        Vec2(vel.x * k, vel.y * k)
    } else {
        vel
    }
    val safePos = Vec2(
        pos.x.coerceIn(-ARENA_HALF_W + 0.65, ARENA_HALF_W - 0.65),
        pos.y.coerceIn(0.65, ARENA_HEIGHT - 0.65),
    )
    return when (tool) {
        ChaosTool.ORB -> Body.dynamic(
            id = id,
            shape = Shape.Circle(0.34),
            material = Material(restitution = 0.84, friction = 0.22),
            mass = 1.0,
            position = safePos,
            velocity = clampedVel,
        )
        ChaosTool.HEAVY -> Body.dynamic(
            id = id,
            shape = Shape.Circle(0.46),
            material = Material(restitution = 0.48, friction = 0.30),
            mass = 5.0,
            position = safePos,
            velocity = clampedVel,
        )
        ChaosTool.CRATE -> Body.dynamic(
            id = id,
            shape = Shape.Box(0.38, 0.38),
            material = Material(restitution = 0.25, friction = 0.55),
            mass = 1.6,
            position = safePos,
            velocity = clampedVel,
            rotation = rotDeg(14.0),
            angularVelocity = (clampedVel.x * 0.4).coerceIn(-12.0, 12.0),
        )
        ChaosTool.PLANK -> Body.dynamic(
            id = id,
            shape = Shape.Box(0.88, 0.16),
            material = Material(restitution = 0.28, friction = 0.50),
            mass = 2.0,
            position = safePos,
            velocity = clampedVel,
            rotation = rotDeg(-8.0),
            angularVelocity = (-clampedVel.x * 0.35).coerceIn(-12.0, 12.0),
        )
    }
}

private fun totalMechanicalEnergyJ(bodies: List<Body>): Double {
    var total = 0.0
    for (b in bodies) {
        if (b.isStatic) continue
        val v2 = b.velocity.x * b.velocity.x + b.velocity.y * b.velocity.y
        val keTrans = 0.5 * b.mass * v2
        val keRot = 0.5 * b.inertia * b.angularVelocity * b.angularVelocity
        val pe = b.mass * GRAVITY_MAGNITUDE * b.position.y.coerceAtLeast(0.0)
        total += keTrans + keRot + pe
    }
    return total
}

private data class ViewportTransform(
    val scale: Float,
    val originX: Float,
    val originY: Float,
) {
    fun toScreen(world: Vec2): Offset = Offset(
        x = originX + (world.x.toFloat() * scale),
        y = originY - (world.y.toFloat() * scale),
    )

    fun toWorld(screen: Offset): Vec2 = Vec2(
        x = ((screen.x - originX) / scale).toDouble(),
        y = ((originY - screen.y) / scale).toDouble(),
    )
}

private fun computeViewport(canvasSize: IntSize): ViewportTransform {
    val w = canvasSize.width.toFloat().coerceAtLeast(1f)
    val h = canvasSize.height.toFloat().coerceAtLeast(1f)
    val pad = 16f
    val worldW = (ARENA_HALF_W * 2.0 + 0.6).toFloat()
    val worldH = (ARENA_HEIGHT + 0.6).toFloat()
    val scale = min((w - pad * 2f) / worldW, (h - pad * 2f) / worldH).coerceAtLeast(10f)
    val originX = w * 0.5f
    val originY = h - pad - (0.3f * scale)
    return ViewportTransform(scale, originX, originY)
}

private fun colorForBody(b: Body): Color {
    if (b.isStatic) return Color(0xFF23252A)
    return when {
        b.shape is Shape.Circle && b.mass >= 4.0 -> Color(0xFFE0E4EC) // steel ball
        b.shape is Shape.Circle -> Orange
        b.id % 3 == 0 -> Color(0xFF4CD964)
        b.id % 3 == 1 -> Color(0xFFF3F3EF)
        else -> Color(0xFFFFA938)
    }
}

@Composable
fun ChaosWorkshopScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)

    val scope = rememberCoroutineScope()
    var preset by remember { mutableStateOf(ChaosPreset.DOMINO) }
    var world by remember { mutableStateOf(PhysicsWorld.create(buildChaosScenario(ChaosPreset.DOMINO))) }
    var running by remember { mutableStateOf(true) }
    var ticksPerFrame by remember { mutableIntStateOf(4) } // 4 * (1/240s) = 60Hz real-time
    var tool by remember { mutableStateOf(ChaosTool.ORB) }
    var checkpoint by remember { mutableStateOf<PhysicsSnapshot?>(null) }
    var statusBanner by remember { mutableStateOf<String?>("Drag anywhere on the grid to sling a body — tap to drop.") }

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var dragNow by remember { mutableStateOf<Offset?>(null) }

    val trails = remember { HashMap<Int, ArrayDeque<Vec2>>() }
    val shockAnim = remember { Animatable(1f) }
    val scanAnim = remember { Animatable(1f) }
    val recoilAnim = remember { Animatable(0f) }
    var hashVersion by remember { mutableIntStateOf(0) }

    fun fireScanline() {
        hashVersion++
        scope.launch {
            scanAnim.snapTo(0f)
            scanAnim.animateTo(1f, tween(420, easing = FastOutSlowInEasing))
        }
    }

    fun loadPreset(next: ChaosPreset) {
        preset = next
        trails.clear()
        world = PhysicsWorld.create(buildChaosScenario(next))
        checkpoint = null
        running = true
        statusBanner = "Loaded ${next.label} · 240Hz deterministic physics"
        fireScanline()
    }

    fun stepWorld(steps: Int) {
        var cur = world
        repeat(steps) {
            if (cur.status !is WorldStatus.Running) return@repeat
            when (val res = cur.step()) {
                is StepResult.Advanced -> cur = res.world
                is StepResult.Rejected -> {
                    cur = res.world
                    running = false
                    statusBanner = "Engine guard: ${res.failure.code.name} at tick ${res.failure.failedTick}"
                    return@repeat
                }
            }
        }
        val aliveIds = HashSet<Int>(cur.bodies.size)
        for (b in cur.bodies) {
            if (b.isStatic) continue
            aliveIds.add(b.id)
            val q = trails.getOrPut(b.id) { ArrayDeque() }
            if (q.size >= 11) q.removeFirst()
            q.addLast(b.position)
        }
        trails.keys.retainAll(aliveIds)
        world = cur
    }

    fun spawnFromGesture(startPx: Offset, endPx: Offset) {
        val vp = computeViewport(canvasSize)
        val spawnPos = vp.toWorld(startPx)
        val dx = startPx.x - endPx.x
        val dy = startPx.y - endPx.y
        val distPx = hypot(dx.toDouble(), dy.toDouble())
        val vel = if (distPx < 14.0) {
            Vec2.ZERO
        } else {
            val vx = (dx / vp.scale) * 3.8
            val vy = (-dy / vp.scale) * 3.8
            Vec2(vx, vy)
        }

        val currentBodies = world.bodies
        val staticBodies = currentBodies.filter { it.isStatic }
        val dynamicBodies = currentBodies.filter { !it.isStatic }
        val keptDynamic = if (dynamicBodies.size >= MAX_DYNAMIC_BODIES) {
            dynamicBodies.drop(dynamicBodies.size - MAX_DYNAMIC_BODIES + 1)
        } else {
            dynamicBodies
        }
        val nextId = ((currentBodies.maxOfOrNull { it.id } ?: 100) + 1)
        val added = makeSpawnBody(tool, nextId, spawnPos, vel)
        val overlapsExisting = (staticBodies + keptDynamic).any { existing ->
            val minSep = existing.shape.cornerRadius + added.shape.cornerRadius + 0.04
            hypot(added.position.x - existing.position.x, added.position.y - existing.position.y) < minSep
        }
        if (overlapsExisting) {
            statusBanner = "Tap an open spot to spawn ${tool.label}"
            return
        }

        val rebuilt = runCatching {
            val scenario = Scenario(
                schemaVersion = SCENARIO_SCHEMA_VERSION,
                engineVersion = CHAOS_SANDBOX_RULESET.engineVersion,
                fixedDt = DT,
                gravity = GRAVITY,
                bodies = staticBodies + keptDynamic + added,
                ruleset = CHAOS_SANDBOX_RULESET,
            )
            PhysicsWorld.create(scenario)
        }
        if (rebuilt.isSuccess) {
            world = rebuilt.getOrThrow()
            val spd = hypot(added.velocity.x, added.velocity.y)
            statusBanner = "Spawned ${tool.label} #${added.id} at ${String.format(Locale.US, "%.1f", spd)} m/s"
        } else {
            statusBanner = "Spawn blocked: ${rebuilt.exceptionOrNull()?.message ?: "out of bounds"}"
        }
    }

    fun triggerShockwave() {
        val bodies = world.bodies.map { b ->
            if (b.isStatic) {
                b
            } else {
                val kickX = (b.position.x * 1.4).coerceIn(-6.0, 6.0)
                val kickY = 7.5
                var vx = b.velocity.x + kickX
                var vy = b.velocity.y + kickY
                val spd = hypot(vx, vy)
                if (spd > V_MAX - 1.5 && spd > 0.0) {
                    val k = (V_MAX - 1.5) / spd
                    vx *= k
                    vy *= k
                }
                Body.dynamic(
                    id = b.id,
                    shape = b.shape,
                    material = b.material,
                    mass = b.mass,
                    position = b.position,
                    velocity = Vec2(vx, vy),
                    rotation = b.rotation,
                    angularVelocity = (b.angularVelocity + if (b.id % 2 == 0) 4.0 else -4.0).coerceIn(-30.0, 30.0),
                )
            }
        }
        runCatching {
            PhysicsWorld.create(
                Scenario(
                    schemaVersion = SCENARIO_SCHEMA_VERSION,
                    engineVersion = CHAOS_SANDBOX_RULESET.engineVersion,
                    fixedDt = DT,
                    gravity = GRAVITY,
                    bodies = bodies,
                    ruleset = CHAOS_SANDBOX_RULESET,
                ),
            )
        }.onSuccess {
            world = it
            running = true
            statusBanner = "Shockwave impulse applied across dynamic bodies."
            scope.launch {
                shockAnim.snapTo(0f)
                shockAnim.animateTo(1f, tween(520, easing = FastOutSlowInEasing))
            }
            scope.launch {
                recoilAnim.snapTo(7f)
                recoilAnim.animateTo(0f, tween(200, easing = FastOutSlowInEasing))
            }
        }
    }

    // 60fps Compose frame clock driving fixed 240Hz deterministic physics steps
    LaunchedEffect(running, ticksPerFrame) {
        while (running) {
            withFrameNanos {
                stepWorld(ticksPerFrame)
            }
        }
    }

    val dynCount = remember(world) { world.bodies.count { !it.isStatic } }
    val totalEnergy = remember(world) { totalMechanicalEnergyJ(world.bodies) }
    val shortHash = remember(world.tick, world.bodies.size) { world.stateHash().take(8) }
    val hair = Paper.copy(alpha = 0.22f)

    Column(
        Modifier
            .fillMaxSize()
            .background(Black)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Top Header + Presets
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        HudPulseDot(
                            color = if (running) Orange else Paper.copy(alpha = 0.35f),
                            dotSize = 6.dp,
                            active = running,
                        )
                        Spacer(Modifier.width(4.dp))
                        BasicText("TAIGA  /  PHYSICS ENGINE", style = geo(700, 8.5.sp, Orange, tracking = 1.4.sp))
                    }
                    CipherHudText(
                        text = "CHAOS WORKSHOP",
                        style = sans(900, 22.sp, Paper, tracking = (-0.8).sp),
                        scrambleKey = preset.name,
                    )
                }
                BasicText(
                    "CLOSE ✕",
                    Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Paper.copy(alpha = 0.10f))
                        .press("cw-close") { onBack() }
                        .padding(horizontal = 11.dp, vertical = 7.dp),
                    style = geo(700, 8.5.sp, Paper, tracking = 0.9.sp),
                )
            }

            Spacer(Modifier.height(8.dp))

            // Preset selector row
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                ChaosPreset.entries.forEach { p ->
                    val active = preset == p
                    val pillBg = rememberErebusColor(if (active) Orange else Paper.copy(alpha = 0.06f), "cw-p-bg-${p.name}")
                    val pillInk = rememberErebusColor(if (active) OnAccent else Paper, "cw-p-ink-${p.name}")
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(6.dp))
                            .background(pillBg)
                            .border(1.dp, if (active) Orange else hair, RoundedCornerShape(6.dp))
                            .press("cw-preset-${p.name}") { loadPreset(p) }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(p.label, style = geo(700, 8.sp, pillInk, tracking = 0.7.sp))
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            // Live Telemetry Strip
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(Paper.copy(alpha = 0.05f))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                BasicText("T:${world.tick}", style = geo(700, 8.sp, Orange, tracking = 0.5.sp))
                BasicText("BODIES:$dynCount", style = geo(700, 8.sp, Paper.copy(alpha = 0.8f), tracking = 0.4.sp))
                BasicText(
                    "E:${String.format(Locale.US, "%.0fJ", totalEnergy)}",
                    style = geo(700, 8.sp, Paper.copy(alpha = 0.8f), tracking = 0.4.sp),
                )
                CipherHudText(
                    text = "#$shortHash",
                    style = geo(700, 8.sp, Paper.copy(alpha = 0.65f), tracking = 0.5.sp),
                    scrambleKey = hashVersion,
                )
            }
        }

        // Interactive Physics Canvas with Tactical Reticle Frame & Kinetic FX
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 10.dp)
                .graphicsLayer { translationY = recoilAnim.value }
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF0B0C0E))
                .border(1.dp, if (world.status is WorldStatus.Failed) Orange else hair, RoundedCornerShape(12.dp))
                .tacticalFrame(
                    bracketColor = Orange.copy(alpha = 0.65f),
                    sheenColor = Color.Transparent,
                    showSheen = false,
                    bracketSize = 11.dp,
                )
                .onSizeChanged { canvasSize = it }
                .pointerInput(tool) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val start = down.position
                        dragStart = start
                        dragNow = start
                        var last = start
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            last = change.position
                            dragNow = last
                            if (!change.pressed) break
                            change.consume()
                        }
                        dragStart = null
                        dragNow = null
                        spawnFromGesture(start, last)
                    }
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val vp = computeViewport(IntSize(size.width.toInt(), size.height.toInt()))
                val gridColor = Paper.copy(alpha = 0.07f)

                // 1-meter drafting grid
                for (gx in -4..4) {
                    val top = vp.toScreen(Vec2(gx.toDouble(), ARENA_HEIGHT))
                    val bot = vp.toScreen(Vec2(gx.toDouble(), 0.0))
                    drawLine(gridColor, top, bot, strokeWidth = 1f)
                }
                for (gy in 0..10) {
                    val left = vp.toScreen(Vec2(-ARENA_HALF_W, gy.toDouble()))
                    val right = vp.toScreen(Vec2(ARENA_HALF_W, gy.toDouble()))
                    drawLine(gridColor, left, right, strokeWidth = 1f)
                }

                // Speed-heated kinetic velocity trails
                world.bodies.forEach { b ->
                    if (b.isStatic) return@forEach
                    val pts = trails[b.id] ?: return@forEach
                    if (pts.size < 2) return@forEach
                    val speed = hypot(b.velocity.x, b.velocity.y).toFloat()
                    if (speed < 0.35f) return@forEach
                    val heat = (speed / 12f).coerceIn(0f, 1f)
                    val baseColor = if (heat > 0.35f) Orange else colorForBody(b)
                    val maxW = when (val sh = b.shape) {
                        is Shape.Circle -> (sh.radius.toFloat() * vp.scale * 0.55f).coerceIn(2f, 12f)
                        is Shape.Box -> (min(sh.hx, sh.hy).toFloat() * vp.scale * 0.6f).coerceIn(2f, 10f)
                    }
                    for (i in 1 until pts.size) {
                        val t = i.toFloat() / pts.size.toFloat()
                        val alpha = (t * t * (0.16f + 0.52f * heat)).coerceIn(0f, 0.72f)
                        drawLine(
                            color = baseColor.copy(alpha = alpha),
                            start = vp.toScreen(pts[i - 1]),
                            end = vp.toScreen(pts[i]),
                            strokeWidth = (maxW * t).coerceAtLeast(1.2f),
                            cap = StrokeCap.Round,
                        )
                    }
                }

                // Expanding dual shockwave radar ring
                val shockP = shockAnim.value
                if (shockP < 0.99f) {
                    val epicentre = vp.toScreen(Vec2(0.0, ARENA_HEIGHT * 0.42))
                    val maxR = hypot(size.width.toDouble(), size.height.toDouble()).toFloat() * 0.75f
                    val fade = (1f - shockP).coerceIn(0f, 1f)
                    drawCircle(
                        color = Orange.copy(alpha = fade * 0.75f),
                        radius = maxR * shockP,
                        center = epicentre,
                        style = Stroke(width = (5f * fade).coerceAtLeast(1.5f)),
                    )
                    if (shockP > 0.12f) {
                        drawCircle(
                            color = Paper.copy(alpha = fade * 0.35f),
                            radius = maxR * (shockP - 0.12f),
                            center = epicentre,
                            style = Stroke(
                                width = 1.5f,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f)),
                            ),
                        )
                    }
                }

                // Draw every physics body (static + dynamic)
                world.bodies.forEach { b ->
                    val center = vp.toScreen(b.position)
                    val deg = -Math.toDegrees(atan2(b.rotation.s, b.rotation.c)).toFloat()
                    val fill = colorForBody(b)
                    val strokeColor = if (b.isStatic) Paper.copy(alpha = 0.28f) else Black.copy(alpha = 0.55f)

                    when (val shape = b.shape) {
                        is Shape.Circle -> {
                            val rPx = shape.radius.toFloat() * vp.scale
                            drawCircle(color = fill, radius = rPx, center = center)
                            drawCircle(color = strokeColor, radius = rPx, center = center, style = Stroke(width = 2f))
                            val spokeEnd = Offset(
                                x = center.x + (b.rotation.c.toFloat() * rPx * 0.85f),
                                y = center.y - (b.rotation.s.toFloat() * rPx * 0.85f),
                            )
                            drawLine(Black.copy(alpha = 0.7f), center, spokeEnd, strokeWidth = 2.5f)
                        }

                        is Shape.Box -> {
                            val wPx = (shape.hx * 2.0).toFloat() * vp.scale
                            val hPx = (shape.hy * 2.0).toFloat() * vp.scale
                            val topLeft = Offset(center.x - wPx * 0.5f, center.y - hPx * 0.5f)
                            rotate(degrees = deg, pivot = center) {
                                drawRect(color = fill, topLeft = topLeft, size = Size(wPx, hPx))
                                drawRect(
                                    color = strokeColor,
                                    topLeft = topLeft,
                                    size = Size(wPx, hPx),
                                    style = Stroke(width = if (b.isStatic) 1.5f else 2f),
                                )
                            }
                        }
                    }
                }

                // Avionics reticle slingshot aim overlay
                val s0 = dragStart
                val s1 = dragNow
                if (s0 != null && s1 != null) {
                    val launchTip = Offset(s0.x + (s0.x - s1.x), s0.y + (s0.y - s1.y))
                    val ringR = 0.42f * vp.scale
                    drawCircle(
                        color = Orange.copy(alpha = 0.16f),
                        radius = ringR,
                        center = s0,
                    )
                    drawCircle(
                        color = Orange.copy(alpha = 0.85f),
                        radius = ringR,
                        center = s0,
                        style = Stroke(
                            width = 1.8f,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(9f, 6f)),
                        ),
                    )
                    val tick = 9f
                    drawLine(Paper.copy(alpha = 0.7f), Offset(s0.x - ringR - tick, s0.y), Offset(s0.x - ringR + 3f, s0.y), 1.6f)
                    drawLine(Paper.copy(alpha = 0.7f), Offset(s0.x + ringR - 3f, s0.y), Offset(s0.x + ringR + tick, s0.y), 1.6f)
                    drawLine(Paper.copy(alpha = 0.7f), Offset(s0.x, s0.y - ringR - tick), Offset(s0.x, s0.y - ringR + 3f), 1.6f)
                    drawLine(Paper.copy(alpha = 0.7f), Offset(s0.x, s0.y + ringR - 3f), Offset(s0.x, s0.y + ringR + tick), 1.6f)

                    drawLine(
                        color = Paper.copy(alpha = 0.35f),
                        start = s0,
                        end = s1,
                        strokeWidth = 1.8f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)),
                    )
                    drawLine(
                        color = Orange.copy(alpha = 0.30f),
                        start = s0,
                        end = launchTip,
                        strokeWidth = 9f,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = Orange,
                        start = s0,
                        end = launchTip,
                        strokeWidth = 3f,
                        cap = StrokeCap.Round,
                    )
                    drawCircle(color = Orange, radius = 5f, center = launchTip)
                    drawCircle(color = Paper.copy(alpha = 0.7f), radius = 11f, center = launchTip, style = Stroke(width = 1.4f))
                }

                // Snapshot / Rewind / Preset calibration scanline sweep
                val scanP = scanAnim.value
                if (scanP < 0.99f) {
                    val scanY = size.height * scanP
                    val bandH = size.height * 0.16f
                    val topY = (scanY - bandH).coerceAtLeast(0f)
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Orange.copy(alpha = 0.24f * (1f - scanP * 0.5f))),
                            startY = topY,
                            endY = scanY,
                        ),
                        topLeft = Offset(0f, topY),
                        size = Size(size.width, (scanY - topY).coerceAtLeast(1f)),
                    )
                    drawLine(
                        color = Orange.copy(alpha = 0.9f * (1f - scanP * 0.4f)),
                        start = Offset(0f, scanY),
                        end = Offset(size.width, scanY),
                        strokeWidth = 2.5f,
                    )
                }
            }

            // Status toast overlay at bottom of arena
            statusBanner?.let { msg ->
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Black.copy(alpha = 0.78f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    BasicText(msg, style = sans(500, 10.5.sp, Paper.copy(alpha = 0.86f)))
                }
            }
        }

        // Bottom Controls Dock
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
            // Spawn tool palette
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                ChaosTool.entries.forEach { t ->
                    val active = tool == t
                    val tBg = rememberErebusColor(if (active) Paper else Paper.copy(alpha = 0.07f), "cw-t-bg-${t.name}")
                    val tInk = rememberErebusColor(if (active) Black else Paper, "cw-t-ink-${t.name}")
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(6.dp))
                            .background(tBg)
                            .border(1.dp, if (active) Paper else hair, RoundedCornerShape(6.dp))
                            .press("cw-tool-${t.name}") { tool = t }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText("+ ${t.label}", style = geo(700, 8.sp, tInk, tracking = 0.6.sp))
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            // Simulation playback & deterministic checkpoint row
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(
                    Modifier
                        .weight(1.2f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (running) Orange else Paper.copy(alpha = 0.14f))
                        .press("cw-play") {
                            if (world.status is WorldStatus.Running) running = !running
                            else loadPreset(preset)
                        }
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        if (running) "PAUSE" else "PLAY",
                        style = geo(700, 8.sp, if (running) OnAccent else Paper, tracking = 0.7.sp),
                    )
                }

                Box(
                    Modifier
                        .weight(0.9f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Paper.copy(alpha = 0.08f))
                        .press("cw-step") {
                            running = false
                            stepWorld(1)
                        }
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText("+1T", style = geo(700, 8.sp, Paper, tracking = 0.6.sp))
                }

                Box(
                    Modifier
                        .weight(0.9f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Paper.copy(alpha = 0.08f))
                        .press("cw-speed") {
                            ticksPerFrame = when (ticksPerFrame) {
                                4 -> 2
                                2 -> 1
                                else -> 4
                            }
                        }
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val spdLbl = when (ticksPerFrame) {
                        1 -> "0.25x"
                        2 -> "0.5x"
                        else -> "1.0x"
                    }
                    BasicText(spdLbl, style = geo(700, 8.sp, Orange, tracking = 0.5.sp))
                }

                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Paper.copy(alpha = 0.08f))
                        .press("cw-shock") { triggerShockwave() }
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText("SHOCK", style = geo(700, 8.sp, Orange, tracking = 0.6.sp))
                }

                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (checkpoint != null) Orange.copy(alpha = 0.25f) else Paper.copy(alpha = 0.08f))
                        .press("cw-snap") {
                            if (world.status is WorldStatus.Running) {
                                val snap = world.snapshot()
                                checkpoint = snap
                                statusBanner = "Checkpoint saved at T:${snap.tick} (#${snap.stateHash.take(8)})"
                                fireScanline()
                            }
                        }
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText("SNAP", style = geo(700, 8.sp, Paper, tracking = 0.6.sp))
                }

                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Paper.copy(alpha = 0.08f))
                        .press("cw-restore") {
                            val snap = checkpoint
                            if (snap != null) {
                                trails.clear()
                                world = snap.restore()
                                statusBanner = "Restored exact tick T:${snap.tick} (#${snap.stateHash.take(8)})"
                                fireScanline()
                            } else {
                                loadPreset(preset)
                            }
                        }
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        if (checkpoint != null) "REWIND" else "RESET",
                        style = geo(700, 8.sp, Paper, tracking = 0.5.sp),
                    )
                }
            }
        }
    }
}
