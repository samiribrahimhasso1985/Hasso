package com.fx3studio.domain.director

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

enum class Joint { NOSE, LEFT_EYE, RIGHT_EYE, LEFT_EAR, RIGHT_EAR, LEFT_SHOULDER, RIGHT_SHOULDER, LEFT_ELBOW, RIGHT_ELBOW, LEFT_WRIST, RIGHT_WRIST, LEFT_HIP, RIGHT_HIP, LEFT_KNEE, RIGHT_KNEE, LEFT_ANKLE, RIGHT_ANKLE }

data class Landmark(val x: Float, val y: Float, val likelihood: Float = 1f)

data class PoseTip(val area: String, val key: String, val text: String, val severity: Severity)

/** Rule-based pose coaching from body landmarks (ML Kit Pose) and face angles. Suggestions only. */
object PoseCoach {
    private fun Map<Joint, Landmark>.ok(j: Joint) = this[j]?.takeIf { it.likelihood >= 0.5f }

    fun analyze(lm: Map<Joint, Landmark>, face: FaceGeometry?, imageW: Int, imageH: Int): List<PoseTip> {
        val tips = mutableListOf<PoseTip>()
        // Head
        if (face != null) {
            when {
                abs(face.yawDeg) < 6 -> tips += PoseTip("head", "head_frontal", "Head is square to the camera. Turn the face 15–30° toward the key light for more depth.", Severity.INFO)
                abs(face.yawDeg) > 40 -> tips += PoseTip("head", "head_profile", "Face turned far away (${abs(face.yawDeg).toInt()}°). Bring the nose back toward the camera so the far eye stays visible.", Severity.WARN)
                else -> tips += PoseTip("head", "head_ok", "Good head turn (${abs(face.yawDeg).toInt()}°).", Severity.OK)
            }
            if (abs(face.rollDeg) > 15) tips += PoseTip("head", "head_tilt_strong", "Head tilt ${abs(face.rollDeg).toInt()}° is strong; reduce to a slight tilt (5–10°).", Severity.WARN)
        }
        val ls = lm.ok(Joint.LEFT_SHOULDER); val rs = lm.ok(Joint.RIGHT_SHOULDER)
        if (ls != null && rs != null) {
            val angle = Math.toDegrees(atan2((rs.y - ls.y).toDouble(), (rs.x - ls.x).toDouble())).let { if (it > 90) it - 180 else if (it < -90) it + 180 else it }
            if (abs(angle) > 10) tips += PoseTip("shoulders", "shoulders_uneven", "Shoulders tilted ${abs(angle).toInt()}°. Level them unless the tilt is intended.", Severity.INFO)
            val shoulderW = hypot((rs.x - ls.x).toDouble(), (rs.y - ls.y).toDouble())
            val faceW = face?.width?.toDouble()
            if (faceW != null && faceW > 0 && shoulderW / faceW > 2.6)
                tips += PoseTip("body", "body_square", "Body is square to the camera. Angle the body 30–45° and turn the face back to camera.", Severity.INFO)
            else if (faceW != null) tips += PoseTip("body", "body_angled", "Body is angled – flattering for portraits.", Severity.OK)
            // Hands
            val lw = lm.ok(Joint.LEFT_WRIST); val rw = lm.ok(Joint.RIGHT_WRIST)
            val lh = lm.ok(Joint.LEFT_HIP); val rh = lm.ok(Joint.RIGHT_HIP)
            val hipY = listOfNotNull(lh?.y, rh?.y).average().takeIf { !it.isNaN() }
            val handsHanging = listOfNotNull(lw, rw).count { w -> hipY != null && abs(w.y - hipY) < shoulderW * 0.25 }
            if (handsHanging == 2) tips += PoseTip("hands", "hands_hanging", "Both hands hang at the sides. Give them a task: in a pocket, holding a lapel, or resting on a chair.", Severity.INFO)
            if (face != null) listOfNotNull(lw, rw).forEach { w ->
                if (w.x in face.left..face.right && w.y in face.top..face.bottom) tips += PoseTip("hands", "hand_covers_face", "A hand covers part of the face.", Severity.WARN)
            }
            if (lw == null && rw == null) tips += PoseTip("hands", "hands_hidden", "Hands not visible – fine for head-and-shoulders portraits.", Severity.OK)
        } else tips += PoseTip("body", "body_not_detected", "Shoulders not detected – pose tips limited to the head.", Severity.INFO)
        // Cropping at joints
        listOf(Joint.LEFT_KNEE, Joint.RIGHT_KNEE, Joint.LEFT_ELBOW, Joint.RIGHT_ELBOW).mapNotNull { j -> lm.ok(j)?.let { j to it } }.forEach { (j, p) ->
            if (p.y > imageH * 0.97f || p.x < imageW * 0.03f || p.x > imageW * 0.97f) tips += PoseTip("framing", "cut_at_joint", "Frame edge cuts at a joint (${j.name.lowercase().replace('_', ' ')}). Crop between joints instead.", Severity.WARN)
        }
        return tips
    }

    /** Group composition tips from all detected faces. */
    fun group(faces: List<FaceGeometry>, imageW: Int): List<PoseTip> {
        if (faces.size < 2) return emptyList()
        val tips = mutableListOf<PoseTip>()
        val ys = faces.map { it.eyeLineY }
        val meanH = faces.map { it.height }.average().toFloat()
        val spread = (ys.maxOrNull()!! - ys.minOrNull()!!) / meanH
        if (spread < 0.35f) tips += PoseTip("group", "group_flat_line", "All heads are at the same height. Vary heights (seat some people, stand others) to form triangles.", Severity.INFO)
        else tips += PoseTip("group", "group_levels", "Varied head heights create a pleasing structure.", Severity.OK)
        val xs = faces.map { it.cx }.sorted()
        val gaps = xs.zipWithNext { a, b -> b - a }
        if (gaps.isNotEmpty() && gaps.max() > meanH * 2.2f) tips += PoseTip("group", "group_gap", "Large gap between people. Move closer so the group reads as one.", Severity.WARN)
        val small = faces.count { it.height < meanH * 0.6f }
        if (small > 0) tips += PoseTip("group", "group_depth", "$small face(s) much smaller – they may be too far back or partly hidden.", Severity.WARN)
        val closed = faces.count { f -> listOfNotNull(f.leftEyeOpen, f.rightEyeOpen).minOrNull()?.let { it < 0.35f } == true }
        if (closed > 0) tips += PoseTip("group", "group_eyes", "$closed person(s) blinking – take another frame.", Severity.PROBLEM)
        return tips
    }
}

/** A pose example drawn from normalised joint positions (0..1) with coaching text. */
data class PoseExample(val id: String, val category: String, val title: Map<String, String>, val steps: Map<String, List<String>>, val joints: Map<Joint, Pair<Float, Float>>)

object PoseLibrary {
    private fun j(vararg p: Pair<Joint, Pair<Float, Float>>) = p.toMap()
    private val base = j(
        Joint.NOSE to (0.5f to 0.16f), Joint.LEFT_SHOULDER to (0.38f to 0.3f), Joint.RIGHT_SHOULDER to (0.62f to 0.3f),
        Joint.LEFT_HIP to (0.42f to 0.58f), Joint.RIGHT_HIP to (0.58f to 0.58f), Joint.LEFT_KNEE to (0.42f to 0.78f), Joint.RIGHT_KNEE to (0.58f to 0.78f),
        Joint.LEFT_ANKLE to (0.42f to 0.96f), Joint.RIGHT_ANKLE to (0.58f to 0.96f),
    )
    val ALL: List<PoseExample> = listOf(
        PoseExample("classic_three_quarter", "portrait",
            mapOf("en" to "Classic three-quarter", "de" to "Klassisch Dreiviertel", "ar" to "وضعية ثلاثة أرباع كلاسيكية"),
            mapOf("en" to listOf("Turn the body 45° away from the camera.", "Weight on the back foot.", "Turn the face back toward the lens.", "Chin slightly forward and down."),
                "de" to listOf("Körper 45° von der Kamera wegdrehen.", "Gewicht auf das hintere Bein.", "Gesicht zurück zur Kamera drehen.", "Kinn leicht nach vorne und unten."),
                "ar" to listOf("أدر الجسم 45° بعيداً عن الكاميرا.", "ضع الوزن على القدم الخلفية.", "أعد الوجه نحو العدسة.", "الذقن للأمام وللأسفل قليلاً.")),
            base + j(Joint.LEFT_SHOULDER to (0.42f to 0.3f), Joint.RIGHT_SHOULDER to (0.6f to 0.31f), Joint.LEFT_ELBOW to (0.36f to 0.45f), Joint.LEFT_WRIST to (0.43f to 0.55f), Joint.RIGHT_ELBOW to (0.66f to 0.45f), Joint.RIGHT_WRIST to (0.6f to 0.56f))),
        PoseExample("hand_on_hip", "portrait",
            mapOf("en" to "Confident hand on hip", "de" to "Selbstbewusst – Hand an der Hüfte", "ar" to "يد على الخصر بثقة"),
            mapOf("en" to listOf("One hand on the hip, elbow pointing back.", "Other arm relaxed.", "Shoulders down and relaxed."),
                "de" to listOf("Eine Hand an die Hüfte, Ellbogen nach hinten.", "Anderer Arm locker.", "Schultern locker nach unten."),
                "ar" to listOf("يد على الخصر والمرفق للخلف.", "الذراع الأخرى مسترخية.", "الكتفان للأسفل ومسترخيان.")),
            base + j(Joint.LEFT_ELBOW to (0.28f to 0.46f), Joint.LEFT_WRIST to (0.41f to 0.57f), Joint.RIGHT_ELBOW to (0.64f to 0.45f), Joint.RIGHT_WRIST to (0.63f to 0.6f))),
        PoseExample("seated_lean", "portrait",
            mapOf("en" to "Seated, leaning forward", "de" to "Sitzend, nach vorne gelehnt", "ar" to "جلوس مع ميل للأمام"),
            mapOf("en" to listOf("Sit on the front edge of the chair.", "Lean slightly toward the camera.", "Forearms resting on the knees."),
                "de" to listOf("Auf die vordere Stuhlkante setzen.", "Leicht zur Kamera lehnen.", "Unterarme auf den Knien ablegen."),
                "ar" to listOf("اجلس على حافة الكرسي الأمامية.", "مِل قليلاً نحو الكاميرا.", "أرح الساعدين على الركبتين.")),
            j(Joint.NOSE to (0.5f to 0.22f), Joint.LEFT_SHOULDER to (0.39f to 0.36f), Joint.RIGHT_SHOULDER to (0.61f to 0.36f), Joint.LEFT_HIP to (0.43f to 0.62f), Joint.RIGHT_HIP to (0.57f to 0.62f),
                Joint.LEFT_KNEE to (0.36f to 0.64f), Joint.RIGHT_KNEE to (0.64f to 0.64f), Joint.LEFT_ANKLE to (0.36f to 0.95f), Joint.RIGHT_ANKLE to (0.64f to 0.95f),
                Joint.LEFT_ELBOW to (0.36f to 0.55f), Joint.LEFT_WRIST to (0.47f to 0.63f), Joint.RIGHT_ELBOW to (0.64f to 0.55f), Joint.RIGHT_WRIST to (0.53f to 0.63f))),
        PoseExample("family_triangle", "family",
            mapOf("en" to "Family triangle", "de" to "Familien-Dreieck", "ar" to "مثلث العائلة"),
            mapOf("en" to listOf("Tallest person in the centre back.", "Parents' heads at different heights.", "Children in front, heads between the adults' shoulders.", "Everyone touching: hands on shoulders."),
                "de" to listOf("Größte Person hinten in der Mitte.", "Köpfe der Eltern auf unterschiedlicher Höhe.", "Kinder vorne, Köpfe zwischen den Schultern der Erwachsenen.", "Körperkontakt: Hände auf Schultern."),
                "ar" to listOf("الأطول في الوسط من الخلف.", "رأسا الوالدين على ارتفاعين مختلفين.", "الأطفال في الأمام ورؤوسهم بين أكتاف الكبار.", "تلامس الجميع: أيدٍ على الأكتاف.")),
            j(Joint.NOSE to (0.5f to 0.12f), Joint.LEFT_SHOULDER to (0.4f to 0.25f), Joint.RIGHT_SHOULDER to (0.6f to 0.25f), Joint.LEFT_HIP to (0.43f to 0.55f), Joint.RIGHT_HIP to (0.57f to 0.55f))),
        PoseExample("couple_close", "family",
            mapOf("en" to "Couple, close and angled", "de" to "Paar, nah und schräg", "ar" to "زوجان قريبان بزاوية"),
            mapOf("en" to listOf("Both bodies angled toward each other.", "Front person's shoulder overlaps the partner's chest.", "Heads close, not touching foreheads."),
                "de" to listOf("Beide Körper zueinander gedreht.", "Schulter der vorderen Person überlappt die Brust des Partners.", "Köpfe nah beieinander."),
                "ar" to listOf("الجسمان مائلان نحو بعضهما.", "كتف الشخص الأمامي يتداخل مع صدر الشريك.", "الرأسان قريبان.")),
            base),
    )
}
