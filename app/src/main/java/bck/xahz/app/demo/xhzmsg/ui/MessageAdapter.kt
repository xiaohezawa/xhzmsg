package bck.xahz.app.demo.xhzmsg.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import bck.xahz.app.demo.xhzmsg.R
import bck.xahz.app.demo.xhzmsg.data.ChatMessage
import com.google.android.material.card.MaterialCardView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 消息列表：Discord 那种「一条一行」，但气泡和头像做了圆角处理，不至于太死板。 */
class MessageAdapter(
    private val context: Context,
    private val ownPubkey: () -> String
) : RecyclerView.Adapter<MessageAdapter.Holder>() {

    private val items = ArrayList<ChatMessage>()
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dayFormat = SimpleDateFormat("M月d日 EEEE", Locale.CHINA)

    fun submit(list: List<ChatMessage>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_message, parent, false)
        return Holder(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val message = items[position]
        val own = message.pubkey == ownPubkey()

        val showDay = position == 0 || !sameDay(items[position - 1].createdAt, message.createdAt)
        holder.day.visibility = if (showDay) View.VISIBLE else View.GONE
        if (showDay) holder.day.text = dayLabel(message.createdAt)

        var name = message.nickname
        if (own) name = "我"
        holder.author.text = name
        holder.author.setTextColor(
            ContextCompat.getColor(context, avatarColorRes(message.pubkey, brand = true))
        )
        holder.time.text = timeFormat.format(Date(message.createdAt * 1000))
        holder.body.text = message.body
        holder.pending.visibility = if (message.pending) View.VISIBLE else View.GONE

        holder.avatar.visibility = if (own) View.GONE else View.VISIBLE
        if (!own) {
            holder.avatar.text = name.take(1)
            holder.avatar.setBackgroundColor(
                ContextCompat.getColor(context, avatarColorRes(message.pubkey, brand = false))
            )
        }

        holder.bubble.setCardBackgroundColor(
            ContextCompat.getColor(
                context,
                if (own) R.color.bubble_own_light else R.color.bubble_light
            )
        )
    }

    private fun avatarColorRes(pubkey: String, brand: Boolean): Int {
        if (brand) return R.color.brand
        val palette = intArrayOf(
            R.color.avatar_a, R.color.avatar_b, R.color.avatar_c,
            R.color.avatar_d, R.color.avatar_e, R.color.avatar_f
        )
        val index = (pubkey.hashCode() and 0x7FFFFFFF) % palette.size
        return palette[index]
    }

    private fun sameDay(a: Long, b: Long): Boolean {
        val ca = Calendar.getInstance().apply { timeInMillis = a * 1000 }
        val cb = Calendar.getInstance().apply { timeInMillis = b * 1000 }
        return ca.get(Calendar.YEAR) == cb.get(Calendar.YEAR) &&
            ca.get(Calendar.DAY_OF_YEAR) == cb.get(Calendar.DAY_OF_YEAR)
    }

    private fun dayLabel(epochSeconds: Long): String {
        val now = Calendar.getInstance()
        val target = Calendar.getInstance().apply { timeInMillis = epochSeconds * 1000 }
        return when {
            now.get(Calendar.YEAR) == target.get(Calendar.YEAR) &&
                now.get(Calendar.DAY_OF_YEAR) == target.get(Calendar.DAY_OF_YEAR) -> "今天"
            else -> dayFormat.format(Date(epochSeconds * 1000))
        }
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val day: TextView = view.findViewById(R.id.message_day)
        val avatar: TextView = view.findViewById(R.id.message_avatar)
        val author: TextView = view.findViewById(R.id.message_author)
        val time: TextView = view.findViewById(R.id.message_time)
        val pending: TextView = view.findViewById(R.id.message_pending)
        val body: TextView = view.findViewById(R.id.message_body)
        val bubble: MaterialCardView = view.findViewById(R.id.message_bubble)
    }
}
