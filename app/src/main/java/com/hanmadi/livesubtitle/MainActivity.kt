package com.hanmadi.livesubtitle

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var etApiKey: EditText
    private lateinit var spinnerLang: Spinner
    private lateinit var spinnerModel: Spinner
    private lateinit var cbInternalAudio: CheckBox
    private lateinit var cbShowOrig: CheckBox
    private lateinit var seekFontSize: SeekBar
    private lateinit var tvFontSizeVal: TextView
    private lateinit var etPrompt: EditText

    private val languages = listOf(
        "영어 (en-US)" to "en-US",
        "일본어 (ja-JP)" to "ja-JP",
        "중국어 (cmn-Hans-CN)" to "cmn-Hans-CN",
        "스페인어 (es-US)" to "es-US",
        "프랑스어 (fr-FR)" to "fr-FR",
        "독일어 (de-DE)" to "de-DE",
        "베트남어 (vi-VN)" to "vi-VN"
    )

    private val models = listOf("gemini-3.8-flash", "gemini-3.5-flash-lite")

    private val promptStream = "당신은 실시간 영상·방송의 한국어 자막 전문 번역가입니다.\n" +
        "1. '당신/그/그녀', '~하는 중이다', 어색한 수동태 직역을 버리고 자연스러운 한국어 구어체(해요체)로 짧게 의역하세요.\n" +
        "2. 의미 없는 추임새(uh, um, you know, えっと, あの 등)는 깔끔하게 덜어내세요.\n" +
        "3. [이전 문맥]은 말투 파악에만 참고하고 반드시 [현재 대사]만 번역해 따옴표·설명 없이 최종 한국어 자막만 출력하세요."

    private val promptDrama = "당신은 넷플릭스 수준의 영화·애니메이션 한국어 자막 번역가입니다.\n" +
        "1. 딱딱한 문어체를 버리고 대사의 감정과 구어 리듬이 살아 있는 한국어 입말(~거든, ~잖아, ~네요, ~죠)로 옮기세요.\n" +
        "2. [이전 문맥]은 참고만 하고 [현재 대사]만 번역해 따옴표나 설명 없이 자막 문장만 출력하세요."

    private val promptLecture = "당신은 IT·비즈니스 실시간 세미나 및 강의 전문 한국어 자막 통역가입니다.\n" +
        "1. 발표자의 추임새를 걸러내고 핵심 의미가 한눈에 들어오도록 깔끔한 해요체로 정돈하세요.\n" +
        "2. 전문 용어와 제품명은 억지로 직역하지 말고 한국 실무 표기 그대로 유지하며 오직 자막만 출력하세요."

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            launchSubtitleService(res.resultCode, res.data)
        } else {
            Toast.makeText(this, "내부 오디오 캡처 권한이 취소되었습니다.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun cardBg(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 36f
        setColor(Color.rgb(17, 24, 39))
        setStroke(2, Color.rgb(30, 41, 59))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("hanmadi_prefs", Context.MODE_PRIVATE)
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.rgb(8, 12, 22)) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 56, 44, 72)
        }

        val title = TextView(this).apply {
            text = "한마디 실시간 구어체 자막"
            textSize = 23f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        val subtitle = TextView(this).apply {
            text = "Mimi 없이 내 폰 내부 소리·마이크를 잡아 다른 앱 위에 구어체 자막을 띄웁니다."
            textSize = 13f
            setTextColor(Color.rgb(148, 163, 184))
            setPadding(0, 8, 0, 32)
        }
        root.addView(title)
        root.addView(subtitle)

        // Card 1: API Key & Language
        val card1 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(36, 32, 36, 32)
        }
        card1.addView(sectionLabel("1. Google Gemini API 키"))
        etApiKey = EditText(this).apply {
            hint = "AIza... 로 시작하는 Gemini API 키 붙여넣기"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("apiKey", ""))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(100, 116, 139))
        }
        card1.addView(etApiKey)

        card1.addView(sectionLabel("2. 영상 출발 언어 고정 (자동 감지 오류 방지)"))
        spinnerLang = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                languages.map { it.first }
            )
        }
        card1.addView(spinnerLang)

        card1.addView(sectionLabel("3. 구어체 번역 모델"))
        spinnerModel = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                models
            )
        }
        card1.addView(spinnerModel)
        root.addView(card1)

        // Card 2: Audio & Overlay Appearance
        val card2 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(36, 32, 36, 32)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 28 }
        }
        cbInternalAudio = CheckBox(this).apply {
            text = "휴대폰 내부 앱 소리 직접 캡처 (유튜브·SOOP·트위치 / 해제 시 마이크)"
            isChecked = true
            setTextColor(Color.WHITE)
        }
        cbShowOrig = CheckBox(this).apply {
            text = "외국어 원문 자막도 함께 표시"
            isChecked = true
            setTextColor(Color.WHITE)
        }
        card2.addView(cbInternalAudio)
        card2.addView(cbShowOrig)

        val savedFont = prefs.getInt("fontSize", 20)
        tvFontSizeVal = TextView(this).apply {
            text = "자막 글자 크기: ${savedFont}sp"
            textSize = 13f
            setTextColor(Color.rgb(203, 213, 225))
            setPadding(0, 18, 0, 8)
        }
        seekFontSize = SeekBar(this).apply {
            max = 16
            progress = (savedFont - 14).coerceIn(0, 16)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    tvFontSizeVal.text = "자막 글자 크기: ${14 + p}sp"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        card2.addView(tvFontSizeVal)
        card2.addView(seekFontSize)
        root.addView(card2)

        // Card 3: Prompt Presets
        val card3 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(36, 32, 36, 32)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 28 }
        }
        card3.addView(sectionLabel("4. 한국어 구어체 말투 프리셋"))
        val presetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        etPrompt = EditText(this).apply {
            setText(prefs.getString("prompt", promptStream))
            setTextColor(Color.rgb(226, 232, 240))
            textSize = 12f
            minLines = 4
        }
        listOf("방송·유튜브" to promptStream, "영화·애니" to promptDrama, "강의·세미나" to promptLecture).forEach { (label, pText) ->
            val b = Button(this).apply {
                text = label
                textSize = 11f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    etPrompt.setText(pText)
                    Toast.makeText(this@MainActivity, "'$label' 말투 적용됨", Toast.LENGTH_SHORT).show()
                }
            }
            presetRow.addView(b)
        }
        card3.addView(presetRow)
        card3.addView(etPrompt)
        root.addView(card3)

        // Action Buttons
        val btnStart = Button(this).apply {
            text = "반투명 자막 오버레이 시작"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setBackgroundColor(Color.rgb(16, 185, 129))
            setTextColor(Color.rgb(6, 9, 17))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 36 }
            setPadding(0, 32, 0, 32)
            setOnClickListener { checkPermissionsAndStart() }
        }
        val btnStop = Button(this).apply {
            text = "실행 중인 자막 종료"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 16 }
            setOnClickListener {
                startService(Intent(this@MainActivity, SubtitleOverlayService::class.java).apply {
                    action = SubtitleOverlayService.ACTION_STOP
                })
            }
        }
        root.addView(btnStart)
        root.addView(btnStop)

        scroll.addView(root)
        setContentView(scroll)
    }

    private fun sectionLabel(txt: String) = TextView(this).apply {
        text = txt
        textSize = 14f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.rgb(52, 211, 153))
        setPadding(0, 16, 0, 8)
    }

    private fun checkPermissionsAndStart() {
        val key = etApiKey.text.toString().trim()
        if (key.isEmpty()) {
            Toast.makeText(this, "먼저 Gemini API 키를 입력해 주세요.", Toast.LENGTH_SHORT).show()
            return
        }

        val chosenFont = 14 + seekFontSize.progress
        getSharedPreferences("hanmadi_prefs", Context.MODE_PRIVATE).edit()
            .putString("apiKey", key)
            .putString("prompt", etPrompt.text.toString())
            .putInt("fontSize", chosenFont)
            .apply()

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "'다른 앱 위에 표시' 권한을 허용한 뒤 다시 시작을 눌러주세요.", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 100)
            return
        }

        if (cbInternalAudio.isChecked) {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projectionLauncher.launch(mpm.createScreenCaptureIntent())
        } else {
            launchSubtitleService(Activity.RESULT_CANCELED, null)
        }
    }

    private fun launchSubtitleService(resultCode: Int, resultData: Intent?) {
        val selectedPair = languages[spinnerLang.selectedItemPosition]
        val langLabel = selectedPair.first.substringBefore(" ")
        val chosenFont = (14 + seekFontSize.progress).toFloat()
        val serviceIntent = Intent(this, SubtitleOverlayService::class.java).apply {
            putExtra("apiKey", etApiKey.text.toString().trim())
            putExtra("langCode", selectedPair.second)
            putExtra("langName", langLabel)
            putExtra("model", models[spinnerModel.selectedItemPosition])
            putExtra("systemPrompt", etPrompt.text.toString())
            putExtra("fontSize", chosenFont)
            putExtra("showOrig", cbShowOrig.isChecked)
            putExtra("resultCode", resultCode)
            if (resultData != null) putExtra("resultData", resultData)
        }
        ContextCompat.startForegroundService(this, serviceIntent)
        Toast.makeText(this, "자막 오버레이 시작! 이제 유튜브·SOOP 등 영상을 재생하세요.", Toast.LENGTH_LONG).show()
        moveTaskToBack(true)
    }
}
