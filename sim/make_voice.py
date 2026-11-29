# 生成一段约 35 秒的英文独白（TTS），作为「人声」素材
import pyttsx3

TEXT = (
    "So last night I went to this new restaurant downtown. "
    "The waiter comes over and he says, welcome, my name is Todd, "
    "and I will be taking care of you tonight. "
    "And I thought, wow, Todd, that is a lot of confidence. "
    "Anyway, the food was amazing, but the music was so loud "
    "that I could barely hear my own thoughts. "
    "You know what I mean? You are sitting there, nodding, smiling, "
    "and you have no idea what the other person just said. "
    "That is my life now. That is every conversation. "
    "But hey, the dessert was worth it."
)

engine = pyttsx3.init()
# 找英文语音
for v in engine.getProperty('voices'):
    name = (v.name or '').lower()
    if 'david' in name or 'zira' in name or 'english' in name:
        engine.setProperty('voice', v.id)
        print('使用语音:', v.name)
        break
engine.setProperty('rate', 175)  # 稍快，接近视频语速
engine.setProperty('volume', 0.9)
engine.save_to_file(TEXT, 'voice_raw.wav')
engine.runAndWait()
print('已生成 voice_raw.wav')
