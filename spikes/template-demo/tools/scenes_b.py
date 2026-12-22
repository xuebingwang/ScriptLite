#!/usr/bin/env python3
"""Scenes 7-12: battle prep, battle HUD, victory popup, settings popup, event, mail."""
from kit import *


def scene_07():
    g = Game("#2a1e3f", "#6a334a", scene="battle")
    g.top_bar("战斗准备")
    g.panel((60, 250, 1020, 536), 28, fill=(22, 20, 44, 225))
    g.text(102, 280, "第 7 章 · 熔岩峡谷", 40)
    for s in range(5):
        icon_star(g, 116 + s * 46, 358, 17, "#ffd95a" if s < 3 else "#6b7280")
    g.text(102, 406, "推荐战力 42,000   消耗体力 6", 26, fill=rgb("#ffd9b8"), shadow=False)
    g.glow(864, 392, 86, (255, 120, 80), 60)
    icon_hero(g, 864, 392, 72, "dragon")
    g.crop(g.img, (790, 318, 938, 466), "s07_boss_portrait", "icon,gradient")
    # power badge
    g.grad_rrect((102, 464, 252, 518), 27, rgb("#ffd35a"), rgb("#d47a16"), outline=rgb("#5a2c08"), width=2.5)
    icon_sword(g, 128, 491, 36)
    g.text(152, 490, "48,920", 28, anchor="lm", fill=rgb("#3a1c00"), shadow=False)
    g.crop(g.img, (102, 464, 252, 518), "s07_power_badge", "text,gradient")
    # team slots
    g.panel((60, 578, 1020, 892), 24, fill=(16, 28, 56, 220))
    g.text(92, 602, "出战队伍", 30)
    slots = [("knight", "星野"), ("mage", "月汐"), ("archer", "青岚"), (None, "空位"), (None, "空位")]
    for i, (st, name) in enumerate(slots):
        cx = 150 + i * 195
        if st:
            icon_hero(g, cx, 750, 62, st)
        else:
            g.circle(cx, 750, 62, fill=(22, 36, 66, 255), outline=(120, 150, 210, 110), width=2)
            g.circle(cx, 750, 52, fill=(14, 24, 46, 255), outline=(120, 150, 210, 80), width=2)
            g.text(cx, 750, "+", 56, anchor="mm", fill=rgb("#7f9bd0"))
        g.text(cx, 842, name, 25, anchor="mm", shadow=False)
    g.crop(g.img, (266, 674, 416, 814), "s07_hero_slot", "icon,gradient")
    # start button
    g.button((300, 938, 780, 1058), "开始战斗", "red", 46, icon="play")
    g.crop(g.img, (450, 950, 600, 1046), "s07_btn_start", "button")
    return g


def scene_08():
    g = Game("#3b1626", "#8a3c30", scene="battle")
    # top HUD
    g.rrect((0, 0, W, 226), 0, fill=(12, 10, 24, 185))
    g.text(48, 54, "星野  Lv.36", 27)
    icon_progress(g, 48, 96, 420, 30, 0.72, "#6ee7a0", "#1d9a62")
    icon_progress(g, 48, 138, 420, 20, 0.44, "#67c7ff", "#2563d8")
    g.text(48, 178, "HP 8,640 / 12,000", 22, fill=rgb("#d8ffe8"), shadow=False)
    g.text(1032, 54, "熔岩巨兽  Lv.40", 27, anchor="ra")
    icon_progress(g, 612, 96, 420, 30, 0.58, "#ff7a6b", "#b1202a")
    icon_progress(g, 612, 138, 420, 20, 0.80, "#ffd35a", "#c27a12")
    g.text(1032, 178, "HP 14,560 / 25,000", 22, anchor="ra", fill=rgb("#ffe0d8"), shadow=False)
    # timer
    g.rrect((470, 46, 610, 106), 30, fill=(10, 14, 30, 235), outline=rgb("#ffd88a"), width=3)
    g.glow(540, 76, 44, (255, 210, 120), 45)
    g.text(540, 75, "02:17", 36, anchor="mm")
    g.crop(g.img, (470, 44, 610, 108), "s08_timer", "text,gradient")
    # floating combo/damage
    g.text(760, 300, "连击 x12", 44, fill=rgb("#ffe45e"), weight="Black")
    g.text(700, 380, "暴击 -1289", 38, fill=rgb("#ff9d7a"))
    # arena floor hint
    g.ellipse((110, 560, 620, 760), fill=(0, 0, 0, 55))
    g.ellipse((560, 600, 1020, 800), fill=(0, 0, 0, 55))
    # skill bar
    g.rrect((40, 840, 1040, 1160), 40, fill=(10, 14, 30, 205), outline=(255, 210, 150, 110), width=2)
    skills = [("fire", "烈焰斩", "#ff7a3d", "#b31e22", "3"), ("heal", "治愈术", "#62e6a0", "#167a55", None),
              ("ice", "冰霜环", "#73d7ff", "#1e5fc2", "8"), ("ult", "星界爆发", "#d08bff", "#5c27b0", None)]
    for i, (kind, name, c1, c2, cd) in enumerate(skills):
        cx = 164 + i * 250
        cy = 980
        g.glow(cx, cy, 74, rgb(c1)[:3], 45)
        g.circle(cx, cy, 64, fill=rgb(c2), outline=rgb("#ffe6a8") if i == 3 else rgb("#d5e6ff"), width=4)
        g.circle(cx, cy, 54, fill=rgb(c1), outline=rgb("#ffffff", 150), width=2)
        if kind == "fire":
            g.polygon([(cx, cy - 38), (cx + 28, cy - 2), (cx + 16, cy + 28), (cx, cy + 36), (cx - 16, cy + 28), (cx - 28, cy - 2)],
                      fill=rgb("#fff1b0"), outline=rgb("#ff5a1f"), width=4)
            g.polygon([(cx, cy - 8), (cx + 14, cy + 16), (cx, cy + 28), (cx - 14, cy + 16)], fill=rgb("#ff6a2a"))
        elif kind == "heal":
            g.rrect((cx - 12, cy - 36, cx + 12, cy + 36), 6, fill=rgb("#ffffff"))
            g.rrect((cx - 36, cy - 12, cx + 36, cy + 12), 6, fill=rgb("#ffffff"))
        elif kind == "ice":
            for a in range(6):
                ang = a * math.pi / 3
                g.line([(cx, cy), (cx + 38 * math.cos(ang), cy + 38 * math.sin(ang))], rgb("#ffffff"), 4)
            g.circle(cx, cy, 12, fill=rgb("#ffffff"))
        else:
            icon_star(g, cx, cy, 36, "#fff0a8", "#7a3bd6")
        if cd:
            g.circle(cx, cy, 54, fill=(8, 10, 24, 130))
            g.text(cx, cy - 2, cd, 46, anchor="mm", weight="Black")
        g.text(cx, 1066, name, 25, anchor="mm", shadow=False)
        if kind == "fire":
            g.crop(g.img, (cx - 64, cy - 64, cx + 64, cy + 64), "s08_skill_fire", "icon,gradient")
        if kind == "heal":
            g.crop(g.img, (cx - 64, cy - 64, cx + 64, cy + 64), "s08_skill_heal", "icon,gradient")
    g.text(540, 1120, "点击技能释放 · 拖动移动角色", 22, anchor="mm", fill=rgb("#bcd1ff"), shadow=False)
    return g


def scene_09():
    g = Game("#243a66", "#4d6fa3", scene="sky")
    g.top_bar("关卡结算")
    g.rrect((0, 0, W, H), 0, fill=(4, 8, 20, 150))
    # dialog
    g.panel((120, 250, 960, 1110), 40, fill=(22, 26, 56, 245), outline=rgb("#ffd88a"))
    g.grad_rrect((160, 270, 920, 360), 30, rgb("#ffe082"), rgb("#c66a18"), outline=rgb("#5a2c08"), width=3)
    g.text(540, 314, "战斗胜利", 50, anchor="mm", weight="Black", stroke=2)
    # star row
    g.glow(540, 470, 92, (255, 220, 110), 70)
    icon_star(g, 400, 476, 38, "#ffd95a")
    icon_star(g, 680, 476, 38, "#ffd95a")
    icon_star(g, 540, 458, 56, "#ffe985")
    g.crop(g.img, (470, 388, 610, 528), "s09_star_badge", "icon,gradient")
    g.text(540, 560, "第 7 章 · 熔岩峡谷   评价 SSS", 30, anchor="mm", fill=rgb("#ffe9b8"))
    # reward cards
    rewards = [("exp", "经验 x1200"), ("chest", "装备宝箱"), ("coin", "金币 x800")]
    for i, (kind, label) in enumerate(rewards):
        x = 180 + i * 250
        g.grad_rrect((x, 608, x + 220, 860), 24, rgb("#3d4b86"), rgb("#1b2248"), outline=rgb("#9cb4f0"), width=2)
        if kind == "exp":
            g.circle(x + 110, 692, 52, fill=(44, 96, 190, 255), outline=rgb("#bfe0ff"), width=3)
            g.text(x + 110, 690, "EXP", 30, anchor="mm")
        elif kind == "chest":
            g.glow(x + 110, 700, 70, (255, 210, 110), 55)
            icon_chest(g, x + 110, 702, 126)
        else:
            icon_coin(g, x + 110, 700, 112)
        g.text(x + 110, 814, label, 26, anchor="mm")
        if i == 1:
            g.crop(g.img, (x + 46, 636, x + 174, 764), "s09_reward_chest", "icon,gradient")
    g.button((280, 958, 428, 1022), "继续", "gold", 30)
    g.button((560, 958, 740, 1022), "再来一次", "blue", 26)
    g.crop(g.img, (280, 958, 428, 1022), "s09_btn_continue", "button")
    g.text(540, 1064, "通关时间 01:42   最高连击 x18", 24, anchor="mm", fill=rgb("#bcd1ff"), shadow=False)
    return g


def scene_10():
    g = Game("#202b4d", "#3d5d8f", scene="sky")
    g.top_bar("系统")
    g.rrect((0, 0, W, H), 0, fill=(4, 8, 20, 150))
    g.panel((110, 260, 970, 1120), 36, fill=(18, 26, 54, 245), outline=rgb("#a9c2f5"))
    g.text(540, 332, "设置", 48, anchor="mm", weight="Black")
    g.circle(904, 326, 24, fill=(120, 30, 40, 255), outline=rgb("#ffb4a8"), width=2)
    g.line([(894, 316), (914, 336)], rgb("#fff0ee"), 5)
    g.line([(914, 316), (894, 336)], rgb("#fff0ee"), 5)
    rows = [("音乐", True, 430), ("音效", False, 526), ("震动", True, 734), ("自动战斗", False, 830)]
    for label, on, y in rows:
        g.rrect((150, y, 930, y + 76), 20, fill=(255, 255, 255, 14))
        g.text(184, y + 37, label, 32, anchor="lm")
        g.rrect((760, y + 10, 904, y + 66), 28, fill=rgb("#2bd48a") if on else (50, 62, 92, 255),
                outline=rgb("#b6ffd8") if on else (130, 150, 190, 140), width=2)
        kx = 874 if on else 790
        g.circle(kx, y + 38, 22, fill=rgb("#ffffff"), outline=(30, 50, 80, 180), width=2)
        if label == "音乐":
            g.crop(g.img, (760, y + 8, 910, y + 68), "s10_toggle_on", "gradient,icon")
    # quality selector and slider rows
    g.rrect((150, 622, 930, 698), 20, fill=(255, 255, 255, 14))
    g.text(184, 659, "画质", 32, anchor="lm")
    for i, q in enumerate(["流畅", "均衡", "高清"]):
        x = 540 + i * 124
        g.rrect((x, 636, x + 108, 684), 18, fill=rgb("#ffd35a") if i == 2 else (36, 54, 92, 255),
                outline=rgb("#fff0b0") if i == 2 else (120, 150, 210, 120), width=2)
        g.text(x + 54, 659, q, 24, anchor="mm", fill=rgb("#3d2400") if i == 2 else rgb("#d6e4ff"), shadow=False)
    g.rrect((150, 926, 930, 990), 20, fill=(255, 255, 255, 14))
    g.text(184, 957, "音量", 32, anchor="lm")
    g.rrect((430, 949, 890, 965), 8, fill=(44, 60, 98, 255))
    g.rrect((430, 949, 705, 965), 8, fill=rgb("#ffd35a"))
    g.circle(705, 957, 24, fill=rgb("#ffffff"), outline=rgb("#ffd35a"), width=4)
    g.crop(g.img, (630, 927, 780, 987), "s10_volume_slider", "gradient,icon")
    g.button((180, 1026, 320, 1090), "取消", "dark", 28)
    g.button((760, 1026, 900, 1090), "确定", "gold", 30)
    g.crop(g.img, (760, 1026, 900, 1090), "s10_btn_confirm", "button")
    return g


def scene_11():
    g = Game("#38205e", "#7a3b84", scene="event")
    g.top_bar("限时活动")
    g.grad_rrect((60, 250, 1020, 560), 30, rgb("#ff9d3c"), rgb("#a62d86"), outline=rgb("#fff0c0"), width=3)
    g.rrect((78, 268, 1002, 542), 22, fill=(255, 255, 255, 16))
    g.text(112, 290, "星界庆典", 56, weight="Black", stroke=2)
    g.text(112, 372, "登录领取限定皮肤与头像框", 28, fill=rgb("#fff4d8"), shadow=False)
    g.glow(856, 410, 100, (255, 236, 170), 70)
    icon_chest(g, 856, 410, 156)
    g.crop(g.img, (100, 278, 250, 428), "s11_event_emblem", "gradient,text")
    # countdown
    g.rrect((112, 476, 256, 528), 26, fill=(22, 12, 44, 220), outline=rgb("#ffd88a"), width=2)
    g.circle(140, 502, 13, fill=rgb("#fff0d0"))
    g.line([(140, 502), (140, 494)], rgb("#5a2c08"), 3)
    g.line([(140, 502), (147, 505)], rgb("#5a2c08"), 3)
    g.text(164, 501, "02:17:45", 23, anchor="lm", fill=rgb("#ffe6a8"))
    g.crop(g.img, (112, 476, 256, 528), "s11_countdown", "text,gradient")
    # event cards
    cards = [("签到好礼", "累计登录 7 天", "gem", "#ff8bc8", "#a12f8f"),
             ("充值返利", "钻石返利 20%", "coin", "#ffd35a", "#c26a16"),
             ("限时兑换", "皮肤碎片商店", "chest", "#7ee06b", "#1e8a58")]
    for i, (title, sub, kind, c1, c2) in enumerate(cards):
        x = 60 + i * 330
        g.panel((x, 620, x + 300, 970), 26, fill=(22, 24, 54, 228), outline=rgb("#f0c8ff"))
        g.grad_rrect((x + 18, 638, x + 282, 822), 20, rgb(c1), rgb(c2), outline=rgb("#fff0d0"), width=2)
        if kind == "gem":
            icon_gem(g, x + 150, 730, 120, "#b8f4ff", "#4a2bd0")
        elif kind == "coin":
            icon_coin(g, x + 150, 730, 116)
        else:
            icon_chest(g, x + 150, 730, 126)
        g.text(x + 150, 860, title, 32, anchor="mm")
        g.text(x + 150, 910, sub, 24, anchor="mm", fill=rgb("#c6d8ff"), shadow=False)
    g.button((340, 1020, 740, 1120), "立即参与", "gold", 44, icon="play")
    g.crop(g.img, (455, 1032, 605, 1114), "s11_btn_join", "button")
    return g


def scene_12():
    g = Game("#1c3152", "#3d5d88", scene="sky")
    g.top_bar("邮件")
    g.pill((760, 174, 1020, 230), "2 封未读", fill=(90, 24, 40, 215), size=25)
    # mail rows
    mails = [("系统公告", "星界庆典版本更新说明", "21:36", "mail"),
             ("活动奖励", "您的公会战奖励已发放", "昨天", "chest"),
             ("好友消息", "月汐：今晚一起打公会战吗？", "昨天", "hero")]
    for i, (sender, subject, time, kind) in enumerate(mails):
        y = 254 + i * 164
        sel = i == 0
        g.panel((60, y, 1020, y + 148), 24, fill=(36, 60, 110, 235) if sel else (16, 30, 58, 210),
                outline=rgb("#ffd88a") if sel else rgb("#7f9bd0"))
        if kind == "mail":
            icon_mail(g, 134, y + 74, 84)
            g.crop(g.img, (92, y + 30, 180, y + 118), "s12_mail_icon", "icon")
        elif kind == "chest":
            icon_chest(g, 134, y + 74, 88)
        else:
            icon_hero(g, 134, y + 74, 44, "mage")
        g.text(208, y + 26, sender, 32)
        g.text(208, y + 82, subject, 25, fill=rgb("#c6d8ff"), shadow=False)
        g.text(984, y + 36, time, 23, anchor="ra", fill=rgb("#ffe6a8"), shadow=False)
        if sel:
            g.circle(986, y + 96, 10, fill=rgb("#ff5d6c"), outline=rgb("#ffd0d4"), width=2)
    # attachment panel
    g.panel((60, 800, 1020, 1150), 28)
    g.text(96, 824, "附件", 34, fill=rgb("#ffe6a8"))
    for i, (kind, label) in enumerate([("potion", "体力药剂 x2"), ("gem", "星钻 x100")]):
        x = 110 + i * 210
        g.grad_rrect((x, 876, x + 180, 1056), 22, rgb("#4b5b9e"), rgb("#1e2852"), outline=rgb("#ffd88a") if i == 1 else rgb("#a9c2f5"), width=2.5)
        if kind == "potion":
            icon_potion(g, x + 90, 962, 110, "#4aa8ff", "#d8f0ff")
        else:
            g.glow(x + 90, 960, 60, (120, 220, 255), 50)
            icon_gem(g, x + 90, 960, 112, "#7be3ff", "#2766d8")
        g.text(x + 90, 1090, label, 24, anchor="mm", shadow=False)
        if i == 1:
            g.crop(g.img, (x + 20, 892, x + 160, 1032), "s12_attachment_gem", "icon,gradient")
    g.text(560, 850, "寄件人：星界运营团队", 25, fill=rgb("#c6d8ff"), shadow=False)
    g.text(560, 904, "感谢您参与星界庆典活动，", 25, fill=rgb("#c6d8ff"), shadow=False)
    g.text(560, 944, "请查收本期活动奖励。", 25, fill=rgb("#c6d8ff"), shadow=False)
    g.button((806, 1000, 954, 1064), "领取附件", "gold", 24)
    g.crop(g.img, (806, 1000, 954, 1064), "s12_btn_claim", "button")
    return g
