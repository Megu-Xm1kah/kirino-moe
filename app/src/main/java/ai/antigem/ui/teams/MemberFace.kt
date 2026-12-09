package ai.antigem.ui.teams

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.teams.Member
import ai.antigem.data.teams.MemberLook
import ai.antigem.data.teams.TeamCore
import ai.antigem.domain.model.AgentKind
import ai.antigem.ui.agents.AgentMark
import coil.compose.AsyncImage
import java.io.File

/** A member's state as its face's ring shows it (docs/teams/02-runtime.md § Member states). */
enum class FaceState { READY, WORKING, CANT_WORK, PAUSED }

/**
 * A still face: the member's own picture when it has one, else the mark of its harness (Claude, Codex, OpenCode, ...).
 * Decoration only for TalkBack. The old pet and emoji looks are no longer offered and draw as the harness mark.
 */
@Composable
fun MemberFace(member: Member, size: Dp, state: FaceState = FaceState.READY, modifier: Modifier = Modifier) {
    val ring = when (state) {
        FaceState.WORKING -> MaterialTheme.colorScheme.primary
        FaceState.CANT_WORK -> Color(0xFF9CA3AF)
        FaceState.PAUSED -> Color(0xFF9CA3AF).copy(alpha = 0.5f)
        FaceState.READY -> Color.Transparent
    }
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(2.dp, ring, CircleShape)
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center
    ) {
        FaceArt(member.look, member.agentKind, member.id, size)
        if (state == FaceState.CANT_WORK) {
            Box(Modifier.align(Alignment.BottomEnd).size(size / 3.2f).clip(CircleShape).background(Color(0xFFF59E0B)), contentAlignment = Alignment.Center) {
                Text("!", fontSize = (size.value / 5).sp, color = Color.White)
            }
        }
    }
}

/** The face inside the ring: the member's picture when set, otherwise its harness mark. */
@Composable
fun FaceArt(look: MemberLook, agent: AgentKind, memberId: String?, size: Dp) {
    val photo = memberId?.takeIf { look.photo.isNotBlank() }?.let { id ->
        runCatching { File(TeamCore.files.memberDir(id), look.photo) }.getOrNull()
    }
    if (look.kind == "photo" && photo != null) {
        AsyncImage(model = photo, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(size).clip(CircleShape))
        return
    }
    AgentMark(agent, Modifier.size(size), size)
}

fun faceStateOf(memberId: String, paused: Boolean, working: Boolean, healthOk: Boolean) = when {
    paused -> FaceState.PAUSED
    working -> FaceState.WORKING
    !healthOk -> FaceState.CANT_WORK
    else -> FaceState.READY
}
