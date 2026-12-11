package app.guna.tracker.claims

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** The falsification ledger as cards, grouped by how each rule is holding up for him. */
@Composable
fun ClaimsScreen(model: ClaimsViewModel) {
    val state by model.state.collectAsState()
    LaunchedEffect(model) { model.refresh() }
    LazyColumn(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Text("What the data says", style = MaterialTheme.typography.titleLarge) }
        when (val current = state) {
            ClaimsState.Loading -> item { Text("Loading...") }
            ClaimsState.Empty -> item { Text(NO_CLAIMS) }
            is ClaimsState.Failed -> item { Text(current.message) }
            is ClaimsState.Shown -> current.groups.forEach { group ->
                item { Text(group.heading, style = MaterialTheme.typography.titleMedium) }
                items(group.claims) { claim -> ClaimCard(claim) }
            }
        }
    }
}

@Composable
private fun ClaimCard(claim: Claim) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(claim.text)
            val detail = claimDetail(claim)
            if (detail.isNotEmpty()) {
                Text(detail, style = MaterialTheme.typography.bodySmall)
            }
            claim.source?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
