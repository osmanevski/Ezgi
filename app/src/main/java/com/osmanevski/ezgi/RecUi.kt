package com.osmanevski.ezgi

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Calendar

// Önerilen ekranı: ne görüneceğine sunucudaki Gemini karar verir (bölümler, sıraları, başlıklar).

private fun mixColor(hex: String): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(Color(0xFF5B3A8C))

private fun greeting(): String = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
    in 5..11 -> "Günaydın"
    in 12..17 -> "Tünaydın"
    in 18..22 -> "İyi akşamlar"
    else -> "İyi geceler"
}

@Composable
fun HomeScreen(vm: PlayerViewModel, onOpenMix: (String) -> Unit, onOpenSettings: () -> Unit) {
    val feed by vm.recFeed.collectAsStateWithLifecycle()
    val loading by vm.recLoading.collectAsStateWithLifecycle()
    val sharing by History.sharing.collectAsStateWithLifecycle()
    val opening by vm.recOpening.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refreshRecs() }

    val f = feed
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(Modifier.statusBarsPadding().padding(start = 16.dp, end = 4.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(greeting(), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    if (!f?.selam.isNullOrBlank()) Text(f!!.selam, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (loading) CircularProgressIndicator(Modifier.padding(12.dp).size(22.dp), strokeWidth = 2.dp)
                else if (sharing == true) IconButton(onClick = { vm.refreshRecs(force = true) }) { Icon(Icons.Default.Refresh, "Yenile") }
            }
        }
        when {
            f == null || f.mixler.isEmpty() -> item { HomeEmpty(sharing == true, onOpenSettings) }
            else -> f.bolumler.forEach { sec ->
                item(key = "b:" + sec.baslik) { SectionHeader(sec.baslik, sec.aciklama) }
                item(key = "c:" + sec.baslik) {
                    when (sec.gorunum) {
                        "mixler" -> MixRow(sec.mixler.mapNotNull { id -> f.mixler.firstOrNull { it.id == id } }, opening, vm, onOpenMix)
                        "kartlar" -> SongCards(sec.sarkilar, opening, vm)
                        "sanatcilar" -> ArtistRow(sec.sanatcilar, opening, vm)
                        else -> Column { sec.sarkilar.forEachIndexed { i, s -> RecSongRow(s, opening, vm) { vm.playRecs(sec.sarkilar, i) } } }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeEmpty(sharing: Boolean, onOpenSettings: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Default.AutoAwesome, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp))
        if (sharing) {
            Text("Mixlerin hazırlanıyor", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("Biraz şarkı dinle; Ezgi dinlediklerine göre sana özel mixler ve öneriler hazırlar. Birkaç saat içinde burada belirir.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp))
        } else {
            Text("Sana özel mixler", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("Mixler ve öneriler dinleme geçmişinden hazırlanır. Bunun için Ayarlar'da dinleme geçmişi paylaşımını aç.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp, bottom = 12.dp))
            Button(onClick = onOpenSettings) { Text("Ayarlar'a git") }
        }
    }
}

@Composable
private fun SectionHeader(title: String, sub: String) {
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 10.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        if (sub.isNotBlank()) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Mix kapağı: mixin rengiyle degrade, adı üstünde. */
@Composable
fun MixCover(mix: RecMix, size: Dp, big: Boolean = false) {
    val c = mixColor(mix.renk)
    Box(
        Modifier.size(size).clip(RoundedCornerShape(if (big) 12.dp else 10.dp))
            .background(Brush.linearGradient(listOf(c, c.copy(alpha = 0.55f).compositeOver(Color.Black)))),
    ) {
        Icon(Icons.Default.AutoAwesome, null, Modifier.align(Alignment.TopEnd).padding(10.dp).size(if (big) 22.dp else 16.dp),
            tint = Color.White.copy(alpha = 0.8f))
        Text(mix.ad, color = Color.White, fontWeight = FontWeight.ExtraBold,
            style = if (big) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
            maxLines = 3, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart).padding(12.dp))
    }
}

private fun Color.compositeOver(bg: Color): Color {
    val a = alpha
    return Color(red * a + bg.red * (1 - a), green * a + bg.green * (1 - a), blue * a + bg.blue * (1 - a), 1f)
}

@Composable
private fun MixRow(mixes: List<RecMix>, opening: String?, vm: PlayerViewModel, onOpen: (String) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(mixes, key = { it.id }) { m ->
            Column(Modifier.width(150.dp).clickable { onOpen(m.id) }) {
                Box {
                    MixCover(m, 150.dp)
                    FilledIconButton(
                        onClick = { vm.playRecs(m.sarkilar, tag = "mix:" + m.id) },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).size(40.dp),
                    ) {
                        if (opening == "mix:" + m.id) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary)
                        else Icon(Icons.Default.PlayArrow, "Çal")
                    }
                }
                Text(m.aciklama, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

@Composable
private fun rememberHit(s: RecSong, vm: PlayerViewModel): SongResolver.Hit? {
    val h by produceState(SongResolver.cached(s), s) { if (value == null) value = vm.recHit(s) }
    return h
}

@Composable
private fun SongCards(songs: List<RecSong>, opening: String?, vm: PlayerViewModel) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        itemsIndexed(songs, key = { _, s -> SongResolver.key(s.baslik, s.sanatci) }) { i, s ->
            val hit = rememberHit(s, vm)
            Column(Modifier.width(140.dp).clickable { vm.playRecs(songs, i) }) {
                Box {
                    RemoteImage(hit?.thumb, 140.dp, 10.dp)
                    if (opening == SongResolver.key(s.baslik, s.sanatci))
                        CircularProgressIndicator(Modifier.align(Alignment.Center).size(32.dp), strokeWidth = 3.dp)
                }
                Text(s.baslik, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp))
                Text(s.neden.ifBlank { s.sanatci }, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ArtistRow(artists: List<RecArtist>, opening: String?, vm: PlayerViewModel) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(artists, key = { it.ad }) { a ->
            Column(Modifier.width(104.dp).clickable { vm.playArtist(a.ad) }, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(104.dp).clip(CircleShape)
                    .background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.surfaceContainerHigh))),
                    contentAlignment = Alignment.Center) {
                    if (opening == "sanatci:" + a.ad) CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp,
                        color = MaterialTheme.colorScheme.onPrimary)
                    else Text(a.ad.take(1).uppercase(), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimary)
                }
                Text(a.ad, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp))
                if (a.neden.isNotBlank()) Text(a.neden, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun RecSongRow(s: RecSong, opening: String?, vm: PlayerViewModel, onClick: () -> Unit) {
    val hit = rememberHit(s, vm)
    val now by vm.now.collectAsStateWithLifecycle()
    val current = hit != null && now.key == "yt:" + hit.video
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(contentAlignment = Alignment.Center) {
            RemoteImage(hit?.thumb, 52.dp, 6.dp)
            if (opening == SongResolver.key(s.baslik, s.sanatci)) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(s.baslik, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold,
                color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            Text(if (s.neden.isNotBlank()) "${s.sanatci} · ${s.neden}" else s.sanatci, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun MixDetail(mix: RecMix, vm: PlayerViewModel, onBack: () -> Unit) {
    val opening by vm.recOpening.collectAsStateWithLifecycle()
    val c = mixColor(mix.renk)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.fillMaxWidth()
                .background(Brush.verticalGradient(listOf(c.copy(alpha = 0.85f), MaterialTheme.colorScheme.background)))
                .statusBarsPadding().padding(bottom = 8.dp)) {
                IconButton(onClick = onBack, modifier = Modifier.padding(4.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Geri") }
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { MixCover(mix, 200.dp, big = true) }
                Text(mix.ad, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp))
                Text(mix.aciklama, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${mix.sarkilar.size} şarkı · Ezgi senin için hazırladı", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    OutlinedIconButton(onClick = { vm.playRecs(mix.sarkilar, shuffle = true, tag = "mix:" + mix.id) }) {
                        Icon(Icons.Default.Shuffle, "Karışık çal")
                    }
                    Spacer(Modifier.width(8.dp))
                    FilledIconButton(onClick = { vm.playRecs(mix.sarkilar, tag = "mix:" + mix.id) }, modifier = Modifier.size(56.dp),
                        colors = IconButtonDefaults.filledIconButtonColors()) {
                        if (opening == "mix:" + mix.id) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary)
                        else Icon(Icons.Default.PlayArrow, "Çal", Modifier.size(32.dp))
                    }
                }
            }
        }
        itemsIndexed(mix.sarkilar, key = { _, s -> SongResolver.key(s.baslik, s.sanatci) }) { i, s ->
            RecSongRow(s, opening, vm) { vm.playRecs(mix.sarkilar, i) }
        }
    }
}

