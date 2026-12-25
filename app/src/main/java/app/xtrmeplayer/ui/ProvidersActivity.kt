package app.xtrmeplayer.ui

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.xtrmeplayer.data.CredentialStore
import app.xtrmeplayer.data.Provider
import app.xtrmeplayer.data.ProviderState
import app.xtrmeplayer.data.ProviderSwitch
import app.xtrmeplayer.databinding.ActivityProvidersBinding
import app.xtrmeplayer.databinding.RowResultBinding

/** The list of providers: use one, rename it, remove it, or add another. */
class ProvidersActivity : ThemedActivity() {
    private lateinit var binding: ActivityProvidersBinding
    private val store by lazy { CredentialStore(this) }
    private val rows = mutableListOf<Row>()

    private class Row(val title: String, val subtitle: String, val provider: Provider?)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityProvidersBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.providerList.layoutManager = LinearLayoutManager(this)
        binding.providerList.adapter = Adapter()
        binding.close.setOnClickListener { finish() }
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun reload() {
        val active = ProviderState.activeId(this)
        rows.clear()
        store.all().forEach { p ->
            // Only the host: a playlist link usually has the username and password in it.
            val host = p.credentials.server.substringAfter("://").let { if (p.credentials.isPlaylist) it.substringBefore('/').substringBefore('?').substringAfterLast('@') else it.trimEnd('/') }
            val login = if (p.credentials.isPlaylist) "playlist" else p.credentials.username
            rows += Row(p.name + if (p.id == active) "   \u00B7  in use" else "", "$host  \u00B7  $login", p)
        }
        rows += Row("+  Add a provider", "Another account or server", null)
        binding.providerList.adapter?.notifyDataSetChanged()
    }

    private fun options(provider: Provider) {
        val active = provider.id == ProviderState.activeId(this)
        val items = mutableListOf<Option>()
        if (!active) items += Option("Use this provider") { ProviderSwitch.activate(this, provider.id) }
        items += Option("Rename") { rename(provider) }
        items += Option("Remove") { confirmRemove(provider) }
        showOptions(this, provider.name, items, withSettings = false)
    }

    private fun rename(provider: Provider) {
        val input = EditText(this).apply { setText(provider.name); setSingleLine() }
        AlertDialog.Builder(this).setTitle("Rename").setView(input)
            .setPositiveButton("Save") { _, _ -> store.rename(provider.id, input.text.toString()); reload() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun confirmRemove(provider: Provider) {
        AlertDialog.Builder(this).setTitle("Remove ${provider.name}?")
            .setMessage("Its saved channels, favourites and watch history on this device are deleted. Your account with the provider is not affected.")
            .setPositiveButton("Remove") { _, _ ->
                val wasActive = provider.id == ProviderState.activeId(this)
                val rest = store.remove(provider.id)
                when {
                    rest.isEmpty() -> startActivity(android.content.Intent(this, SetupActivity::class.java)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
                    wasActive -> ProviderSwitch.activate(this, rest.first().id)
                    else -> reload()
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            object : RecyclerView.ViewHolder(RowResultBinding.inflate(LayoutInflater.from(parent.context), parent, false).root.also { it.scaleOnFocus(1.02f) }) {}

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val row = rows[position]
            val b = RowResultBinding.bind(holder.itemView)
            b.resultTitle.text = row.title
            b.resultSub.text = row.subtitle
            holder.itemView.setOnClickListener { row.provider?.let(::options) ?: startActivity(SetupActivity.addIntent(this@ProvidersActivity)) }
            holder.itemView.setOnLongClickListener { row.provider?.let { options(it); true } ?: false }
        }
    }
}

/** A short list of providers to switch between (Main menu tile and the Switch provider entry of context menus). */
fun showProviderPicker(context: Context) {
    val store = CredentialStore(context)
    val active = ProviderState.activeId(context)
    showOptions(context, "Provider", store.all().map { p ->
        Option((if (p.id == active) "\u2713  " else "") + p.name) { if (p.id != active) ProviderSwitch.activate(context, p.id) }
    }, withSettings = false)
}
