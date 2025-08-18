package com.example.progrpg

import android.os.Bundle
import android.util.Log
import android.view.Menu
import android.view.MenuItem
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.navigation.NavigationView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.navigation.findNavController
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.ui.AppBarConfiguration
import androidx.navigation.ui.navigateUp
import androidx.navigation.ui.setupActionBarWithNavController
import androidx.navigation.ui.setupWithNavController
import com.example.progrpg.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var appBarConfiguration: AppBarConfiguration
    private lateinit var binding: ActivityMainBinding

    // injected via buildConfigField in module build.gradle.kts
    private val API_KEY: String = BuildConfig.OPENROUTER_API_KEY

    private val client = OkHttpClient()
    private val history = mutableListOf<Pair<String, String>>() // ("system","..."), ("user","..."), ("assistant","...")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // debug: length of key (do not ship this)
        Log.d("OPENROUTER", "OPENROUTER_KEY_LEN=${API_KEY.length}")

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.appBarMain?.toolbar)

        val chatLog = findViewById<TextView?>(R.id.chatLog)
        val inputEdit = findViewById<EditText?>(R.id.inputEdit)
        val sendBtn = findViewById<Button?>(R.id.sendBtn)
        val scrollView = findViewById<ScrollView?>(R.id.scrollView)

        val systemPrompt = """
            You are a helpful tabletop RPG Dungeon Master. Keep replies short (2-4 sentences).
        """.trimIndent()
        history.add("system" to systemPrompt)
        chatLog?.append("System: (DM mode enabled)\n\n")

        sendBtn?.setOnClickListener {
            val userText = inputEdit?.text?.toString()?.trim()
            if (!userText.isNullOrEmpty()) {
                inputEdit.setText("")
                appendToChat(chatLog, "You: $userText\n\n")
                history.add("user" to userText)
                lifecycleScope.launch {
                    val dmReply = callOpenRouterAndGetReply(history)
                    if (dmReply != null) {
                        history.add("assistant" to dmReply)
                        appendToChat(chatLog, "DM: $dmReply\n\n")
                        scrollView?.post { scrollView.fullScroll(ScrollView.FOCUS_DOWN) }
                    } else {
                        appendToChat(chatLog, "DM: (no reply or error)\n\n")
                    }
                }
            }
        }

        binding.appBarMain?.fab?.setOnClickListener { view ->
            Snackbar.make(view, "Replace with your own action", Snackbar.LENGTH_LONG)
                .setAction("Action", null)
                .setAnchorView(R.id.fab)
                .show()
        }

        val navHostFragment =
            supportFragmentManager.findFragmentById(R.id.nav_host_fragment_content_main) as NavHostFragment?
        val navController = navHostFragment?.navController

        binding.navView?.let { navView ->
            appBarConfiguration = AppBarConfiguration(
                setOf(R.id.nav_transform, R.id.nav_reflow, R.id.nav_slideshow, R.id.nav_settings),
                binding.drawerLayout
            )
            navController?.let {
                setupActionBarWithNavController(it, appBarConfiguration)
                navView.setupWithNavController(it)
            }
        }

        binding.appBarMain?.contentMain?.bottomNavView?.let { bottomNav ->
            appBarConfiguration = AppBarConfiguration(
                setOf(R.id.nav_transform, R.id.nav_reflow, R.id.nav_slideshow)
            )
            navController?.let {
                setupActionBarWithNavController(it, appBarConfiguration)
                bottomNav.setupWithNavController(it)
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        val result = super.onCreateOptionsMenu(menu)
        val navView: NavigationView? = findViewById(R.id.nav_view)
        if (navView == null) {
            menuInflater.inflate(R.menu.overflow, menu)
        }
        return result
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.nav_settings -> {
                val navController = findNavController(R.id.nav_host_fragment_content_main)
                navController.navigate(R.id.nav_settings)
            }
        }
        return super.onOptionsItemSelected(item)
    }

    override fun onSupportNavigateUp(): Boolean {
        val navController = findNavController(R.id.nav_host_fragment_content_main)
        return ::appBarConfiguration.isInitialized && (navController.navigateUp(appBarConfiguration) || super.onSupportNavigateUp())
    }

    private fun appendToChat(chatLog: TextView?, text: String) {
        if (chatLog == null) return
        runOnUiThread { chatLog.append(text) }
    }

    // ===== OpenRouter call (correct endpoint & robust parsing) =====
    private suspend fun callOpenRouterAndGetReply(history: List<Pair<String, String>>): String? {
        return withContext(Dispatchers.IO) {
            try {
                if (API_KEY.isBlank()) {
                    Log.e("OpenRouter", "API key is empty")
                    return@withContext "ERROR: OpenRouter API key is missing"
                }

                // Build messages: each message.content is an array of {type:"text", text:"..." }
                val messages = JSONArray()
                for ((role, text) in history) {
                    val msg = JSONObject()
                    msg.put("role", role)
                    val contentArr = JSONArray()
                    val contentItem = JSONObject()
                    contentItem.put("type", "text")
                    contentItem.put("text", text)
                    contentArr.put(contentItem)
                    msg.put("content", contentArr)
                    messages.put(msg)
                }

                val body = JSONObject().apply {
                    put("model", "openai/gpt-oss-20b:free")
                    put("messages", messages)
                    put("temperature", 0.7)
                    put("max_tokens", 512)
                }

                val mediaType = "application/json; charset=utf-8".toMediaType()
                val requestBody = body.toString().toRequestBody(mediaType)

                // Use the API domain (not the marketing domain) to avoid redirects that strip headers
                // Use this exact URL (per OpenRouter docs)
                val url = "https://openrouter.ai/api/v1/chat/completions"


                val request = Request.Builder()
                    .url(url)
                    .post(requestBody)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Authorization", "Bearer $API_KEY")
                    .build()

                client.newCall(request).execute().use { response ->
                    val respStr = response.body?.string()
                    Log.d("OpenRouter", "REQUEST to $url")
                    Log.d("OpenRouter", "HTTP ${response.code} ${response.message}")
                    Log.d("OpenRouter", "Body (truncated): ${respStr?.take(1000)}")

                    if (respStr != null && respStr.trimStart().startsWith("<")) {
                        // HTML returned -> wrong URL, redirect, or hosting block
                        return@withContext "ERROR: Received HTML response (not JSON). Check endpoint/DNS/proxy. Starts with: ${respStr.take(200)}"
                    }

                    if (!response.isSuccessful) {
                        // Return server response for easier debug (403/401 etc)
                        return@withContext "ERROR ${response.code}: ${response.message}\n${respStr ?: "no body"}"
                    }

                    if (respStr.isNullOrEmpty()) return@withContext null

                    val j = JSONObject(respStr)
                    val choices = j.optJSONArray("choices")
                    if (choices != null && choices.length() > 0) {
                        val choice0 = choices.getJSONObject(0)

                        // Expecting: choices[0].message.content -> array of {type,text}
                        val messageObj = choice0.optJSONObject("message")
                        if (messageObj != null) {
                            val contentArray = messageObj.optJSONArray("content")
                            if (contentArray != null && contentArray.length() > 0) {
                                val sb = StringBuilder()
                                for (i in 0 until contentArray.length()) {
                                    val item = contentArray.getJSONObject(i)
                                    val t = item.optString("text", null)
                                    if (!t.isNullOrEmpty()) {
                                        if (sb.isNotEmpty()) sb.append("\n")
                                        sb.append(t)
                                    }
                                }
                                if (sb.isNotEmpty()) return@withContext sb.toString()
                            }
                            // fallback: messageObj.content as plain string
                            val simple = messageObj.optString("content", null)
                            if (!simple.isNullOrEmpty()) return@withContext simple
                        }

                        // fallback: choices[0].text
                        val text = choice0.optString("text", null)
                        if (!text.isNullOrEmpty()) return@withContext text
                    }

                    return@withContext findFirstTextRecursively(JSONObject(respStr))
                }
            } catch (e: Exception) {
                Log.e("OpenRouter", "Exception calling OpenRouter", e)
                return@withContext "EXCEPTION: ${e.message}"
            }
        }
    }

    // Recursive search for "text" in an arbitrary JSON value
    private fun findFirstTextRecursively(node: Any?): String? {
        try {
            when (node) {
                is JSONObject -> {
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = node.opt(k)
                        if (k.equals("text", ignoreCase = true) && v is String) return v
                        val r = findFirstTextRecursively(v)
                        if (r != null) return r
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        val v = node.opt(i)
                        val r = findFirstTextRecursively(v)
                        if (r != null) return r
                    }
                }
            }
        } catch (e: Exception) {
            return null
        }
        return null
    }
}
