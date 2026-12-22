#!/usr/bin/env python3
"""Scenes 1-6: home, heroes, bag, shop, quests, guild."""
from kit import *


def scene_01():
    g = Game("#1a2b55", "#3b6aa6", scene="sky")
    g.top_bar("主城")
    # daily quest panel
    g.panel((60, 250, 1020, 520), 28)
    g.rrect((86, 274, 996, 496), 20, fill=(22, 38, 74, 200))
    icon_scroll(g, 140, 374, 104)
    g.text(212, 292, "每日任务 · 清理哥布林营地", 33)
    g.text(212, 342, "进度 3 / 5   奖励：金币 x500", 25, fill=rgb("#b9d2ff", 255), shadow=False)
    icon_progress(g, 212, 398, 560, 28, 0.6)
    g.button((836, 424, 976, 488), "领取", "gold", 28)
    g.crop(g.img, (836, 424, 976, 488), "s01_btn_claim", "button")
    # main CTA
    g.button((250, 610, 830, 730), "开始冒险", "gold", 44, icon="sword")
    g.circle(900, 670, 62, fill=(18, 32, 66, 235), outline=rgb("#f5cf7a"), width=4)
    g.circle(900, 670, 52, fill=(44, 88, 160, 255))
    icon_sword(g, 900, 670, 82)
    g.crop(g.img, (836, 606, 964, 734), "s01_sword_emblem", "icon,gradient")
    # quick entries
    entries = [("背包", 60, "bag"), ("商店", 300, "shop"), ("英雄", 540, "hero")]
    for label, x, ic in entries:
        g.grad_rrect((x, 820, x + 200, 1040), 24, rgb("#35558f"), rgb("#172749"), outline=rgb("#9bbcf5"), width=2.5)
        if ic == "bag":
            icon_bag(g, x + 100, 912, 118)
        elif ic == "shop":
            icon_coin(g, x + 100, 910, 116)
        else:
            icon_hero(g, x + 100, 910, 62, "mage")
        g.text(x + 100, 1002, label, 30, anchor="mm")
    g.crop(g.img, (100, 850, 220, 970), "s01_icon_bag", "icon,gradient")
    g.text(880, 892, "LIVE", 42, anchor="mm", fill=rgb("#ffe5a0"))
    return g


def scene_02():
    g = Game("#25204d", "#4d3c85", scene="sky")
    g.top_bar("英雄")
    tabs = ["全部", "战士", "法师", "游侠"]
    for i, t in enumerate(tabs):
        x = 60 + i * 150
        g.rrect((x, 250, x + 132, 306), 28, fill=rgb("#ffd35a") if i == 0 else (16, 28, 56, 200),
                outline=rgb("#fff0b0") if i == 0 else (120, 150, 220, 100), width=2)
        g.text(x + 66, 276, t, 28, fill=rgb("#3d2400") if i == 0 else rgb("#e6f0ff"), anchor="mm", shadow=i != 0)
    g.button((900, 250, 1020, 306), "筛选", "dark", 24)
    styles = [("星界骑士", "knight", 5), ("月影法师", "mage", 4), ("森林游侠", "archer", 4), ("圣光牧师", "priest", 5)]
    for idx, (name, style, stars) in enumerate(styles):
        cx0 = 60 + (idx % 2) * 510
        cy0 = 340 + (idx // 2) * 400
        g.grad_rrect((cx0, cy0, cx0 + 450, cy0 + 360), 28, rgb("#34467f"), rgb("#151f45"),
                     outline=rgb("#e8c36b") if idx == 0 else rgb("#8299d8"), width=3)
        g.rrect((cx0 + 16, cy0 + 16, cx0 + 434, cy0 + 344), 22, fill=(255, 255, 255, 16))
        icon_hero(g, cx0 + 112, cy0 + 122, 72 if idx == 2 else 76, style)
        g.text(cx0 + 222, cy0 + 66, name, 36)
        for s in range(stars):
            icon_star(g, cx0 + 236 + s * 31, cy0 + 132, 13)
        g.text(cx0 + 222, cy0 + 158, f"Lv. {36 - idx * 3}   战力 {48920 - idx * 3120:,}", 23,
               fill=rgb("#c4d7ff"), shadow=False)
        g.button((cx0 + 300, cy0 + 274, cx0 + 426, cy0 + 328), "升级", "gold" if idx == 0 else "blue", 26)
        if idx == 0:
            g.crop(g.img, (cx0 + 300, cy0 + 274, cx0 + 426, cy0 + 328), "s02_btn_upgrade", "button")
        if idx == 2:
            g.crop(g.img, (cx0 + 40, cy0 + 50, cx0 + 184, cy0 + 194), "s02_portrait_archer", "icon")
        if idx == 0:
            g.crop(g.img, (cx0 + 216, cy0 + 46, cx0 + 366, cy0 + 126), "s02_hero_title", "text")
    g.text(540, 1160, "左右滑动查看更多英雄", 24, fill=rgb("#a9c0ef"), anchor="mm", shadow=False)
    return g


def scene_03():
    g = Game("#173a44", "#2e6f70", scene="sky")
    g.top_bar("背包")
    g.pill((788, 176, 1020, 232), "容量 34 / 60", fill=(8, 24, 38, 210), size=25)
    # item grid 4 x 2
    icons = ["potion", "sword", "gem", "scroll", "shield", "heart", "chest", "potion2"]
    rar = [("#4a2a5e", "#8f4bb5", "#f0b6ff"), ("#2d4a78", "#3e7fd0", "#b9dcff"),
           ("#1f4f68", "#35a7c7", "#aef1ff"), ("#5c4420", "#b98632", "#ffe2a0"),
           ("#2b4470", "#5b8ad6", "#d0e2ff"), ("#5a2338", "#b3486c", "#ffd0de"),
           ("#5c3b16", "#d18a2d", "#ffe4aa"), ("#3d2c63", "#7452b8", "#e2d0ff")]
    for j in range(2):
        for i in range(4):
            x = 60 + i * 232
            y = 270 + j * 228
            top, bot, hi = [rgb(c) for c in rar[j * 4 + i]]
            g.grad_rrect((x, y, x + 212, y + 212), 22, bot, top, outline=hi, width=2.5)
            cxx, cyy = x + 106, y + 100
            kind = icons[j * 4 + i]
            if kind == "potion":
                icon_potion(g, cxx, cyy, 118, "#ff5470")
            elif kind == "potion2":
                icon_potion(g, cxx, cyy, 118, "#4aa8ff", "#d8f0ff")
            elif kind == "sword":
                icon_sword(g, cxx, cyy, 124)
            elif kind == "gem":
                icon_gem(g, cxx, cyy, 124, "#7be3ff", "#2766d8")
            elif kind == "scroll":
                icon_scroll(g, cxx, cyy, 118)
            elif kind == "shield":
                icon_shield(g, cxx, cyy, 124)
            elif kind == "heart":
                icon_heart(g, cxx, cyy, 122)
            elif kind == "chest":
                icon_chest(g, cxx, cyy, 124)
            g.text(x + 106, y + 188, f"x{3 + (i + j) % 5}", 22, anchor="mm")
            g.rrect((x + 14, y + 14, x + 62, y + 42), 10, fill=(8, 16, 34, 170))
            g.text(x + 38, y + 27, "稀有" if (i + j) % 3 else "史诗", 16, anchor="mm",
                   fill=rgb("#ffe6a8"), shadow=False)
    # selected detail panel
    g.panel((60, 760, 1020, 1150), 28)
    g.grad_rrect((100, 802, 300, 1002), 24, rgb("#ff7b8e"), rgb("#8a2244"), outline=rgb("#ffd4dc"), width=3)
    g.rrect((112, 814, 288, 990), 18, fill=(255, 255, 255, 22))
    icon_potion(g, 200, 902, 132, "#ff5470")
    g.crop(g.img, (125, 827, 275, 977), "s03_item_potion", "item,gradient")
    g.text(336, 812, "生命药剂", 42)
    g.text(336, 872, "品质：稀有    数量：3", 26, fill=rgb("#ffe1a6"), shadow=False)
    g.text(336, 922, "使用后立即恢复 1200 点生命值，", 25, fill=rgb("#c6d8ff"), shadow=False)
    g.text(336, 958, "战斗外可用，冷却时间 5 秒。", 25, fill=rgb("#c6d8ff"), shadow=False)
    g.button((720, 1024, 860, 1088), "使用", "gold", 30)
    g.button((880, 1024, 1000, 1088), "出售", "blue", 28)
    g.crop(g.img, (720, 1024, 860, 1088), "s03_btn_use", "button")
    g.crop(g.img, (880, 1024, 1000, 1088), "s03_btn_sell", "button")
    return g


def scene_04():
    g = Game("#3a1f3f", "#7a3d4e", scene="sky")
    g.top_bar("商店")
    # offer banner
    g.grad_rrect((60, 250, 1020, 480), 28, rgb("#ffb347"), rgb("#c0447c"), outline=rgb("#fff0c0"), width=3)
    g.rrect((76, 266, 1004, 464), 20, fill=(255, 255, 255, 18))
    g.text(116, 292, "每日特惠", 52, weight="Black")
    g.text(116, 366, "传说装备礼包  限时 5 折", 30, fill=rgb("#fff6d8"), shadow=False)
    g.pill((116, 414, 330, 464), "仅限今日", fill=(92, 20, 38, 200), size=24)
    g.glow(864, 366, 96, (255, 232, 150), 60)
    icon_chest(g, 864, 366, 150)
    g.crop(g.img, (730, 270, 880, 420), "s04_offer_badge", "gradient,icon")
    # item cards
    names = [("烈焰法杖", "gem"), ("森林之心", "potion"), ("远征宝箱", "chest")]
    prices = ["680", "1280", "3280"]
    for i, ((name, kind), price) in enumerate(zip(names, prices)):
        x = 60 + i * 330
        g.panel((x, 530, x + 300, 1010), 26, fill=(20, 26, 52, 225))
        g.grad_rrect((x + 20, 550, x + 280, 800), 20, rgb("#3d4a8c"), rgb("#1a2148"), outline=rgb("#9aaeea"), width=2)
        g.glow(x + 150, 668, 78, (140, 190, 255), 40)
        if kind == "gem":
            icon_gem(g, x + 150, 668, 132, "#ffb86b", "#d0442e")
        elif kind == "potion":
            icon_potion(g, x + 150, 668, 128, "#63e39a", "#d8ffe8")
        else:
            icon_chest(g, x + 150, 668, 136)
        g.text(x + 150, 838, name, 32, anchor="mm")
        # price pill (only first is cropped as template)
        g.rrect((x + 24, 870, x + 154, 918), 24, fill=(8, 12, 28, 225), outline=(255, 208, 100, 180), width=2)
        icon_coin(g, x + 48, 894, 34)
        g.text(x + 72, 893, price, 25, anchor="lm", fill=rgb("#ffe6a0"))
        if i == 0:
            g.crop(g.img, (x + 20, 868, x + 160, 920), "s04_price_tag", "text,icon")
        g.button((x + 76, 940, x + 224, 996), "购买", "gold" if i == 0 else "blue", 28)
        if i == 0:
            g.crop(g.img, (x + 76, 940, x + 224, 996), "s04_btn_buy", "button")
    return g


def scene_05():
    g = Game("#253a68", "#4b6fa8", scene="sky")
    g.top_bar("任务")
    g.panel((60, 250, 1020, 520), 28)
    # main-quest seal
    g.circle(148, 366, 56, fill=(120, 30, 36, 255), outline=rgb("#ffd88a"), width=4)
    g.circle(148, 366, 44, fill=(164, 48, 52, 255), outline=rgb("#ffe4ae"), width=2)
    g.text(148, 364, "主线", 26, anchor="mm")
    g.text(228, 286, "主线 · 远古遗迹的秘密", 36)
    g.text(228, 342, "击败遗迹守卫，取回星界碎片", 25, fill=rgb("#c6d8ff"), shadow=False)
    icon_progress(g, 228, 398, 460, 28, 0.75, "#ffb84d", "#d0731b")
    g.text(706, 411, "3 / 4", 22, anchor="lm", fill=rgb("#ffe3ad"), shadow=False)
    g.button((840, 414, 980, 478), "前往", "blue", 28)
    g.crop(g.img, (840, 414, 980, 478), "s05_btn_go", "button")
    # daily rows
    rows = [("每日 · 收集星尘", "探索任意关卡 3 次", 0.64, "3/5", "scroll"),
            ("每日 · 英雄训练", "升级任意英雄 1 次", 0.0, "0/1", "shield"),
            ("每周 · 公会捐献", "完成公会捐献 5 次", 1.0, "5/5", "gem")]
    for i, (title, sub, ratio, num, ic) in enumerate(rows):
        y = 552 + i * 204
        g.panel((60, y, 1020, y + 176), 24, fill=(18, 34, 66, 220))
        g.rrect((90, y + 28, 214, y + 152), 20, fill=(32, 54, 100, 255), outline=rgb("#9dbcf5"), width=2)
        if ic == "scroll":
            icon_scroll(g, 152, y + 88, 96)
            g.crop(g.img, (104, y + 40, 200, y + 136), "s05_icon_scroll", "icon")
        elif ic == "shield":
            icon_shield(g, 152, y + 90, 96, "#7ee06b")
        else:
            icon_gem(g, 152, y + 90, 94, "#ff9de0", "#b3277f")
        g.text(246, y + 30, title, 32)
        g.text(246, y + 78, sub, 24, fill=rgb("#bcd1ff"), shadow=False)
        icon_progress(g, 246, y + 120, 370, 26, ratio)
        g.text(634, y + 132, num, 22, anchor="lm", fill=rgb("#ffe3ad"), shadow=False)
        if i == 0:
            g.crop(g.img, (246, y + 106, 396, y + 160), "s05_progress_bar", "text,gradient")
        g.button((820, y + 60, 960, y + 124), "领取" if i == 0 else "前往", "gold" if i == 0 else "dark", 26)
    return g


def scene_06():
    g = Game("#1d3340", "#3d6b65", scene="sky")
    g.top_bar("公会")
    g.panel((60, 250, 1020, 630), 28)
    g.circle(218, 426, 82, fill=(16, 28, 54, 255), outline=rgb("#ffe19a"), width=5)
    g.circle(218, 426, 68, fill=(44, 96, 160, 255), outline=rgb("#ffe9b8"), width=2)
    icon_shield(g, 218, 426, 96, "#5aa6ff")
    g.crop(g.img, (136, 344, 286, 494), "s06_guild_crest", "icon,gradient")
    g.text(336, 294, "星辉骑士团", 46)
    g.text(336, 360, "等级 12 · 成员 38 / 50", 26, fill=rgb("#c6d8ff"), shadow=False)
    g.text(336, 402, "公会宣言：每周三、周六晚 8 点公会战", 24, fill=rgb("#b3e6d8"), shadow=False)
    icon_progress(g, 336, 456, 420, 28, 0.82, "#8be3ff", "#2f8fd8")
    g.text(336, 504, "活跃度 8,240 / 10,000", 23, fill=rgb("#cfe8ff"), shadow=False)
    g.button((820, 446, 960, 510), "捐献", "gold", 28)
    g.button((820, 532, 960, 596), "公会战", "red", 27)
    g.crop(g.img, (820, 446, 960, 510), "s06_btn_donate", "button")
    g.crop(g.img, (820, 532, 960, 596), "s06_btn_guildwar", "button")
    # members
    g.panel((60, 666, 1020, 900), 24, fill=(14, 28, 52, 215))
    g.text(92, 690, "在线成员", 30)
    styles = ["knight", "mage", "archer", "priest", "rogue"]
    for i, st in enumerate(styles):
        icon_hero(g, 148 + i * 142, 790, 44, st)
        g.text(148 + i * 142, 854, ["星野", "月汐", "青岚", "白露", "夜航"][i], 22, anchor="mm", shadow=False)
    g.button((864, 706, 992, 754), "邀请", "blue", 24)
    # announcement
    g.panel((60, 930, 1020, 1150), 24, fill=(14, 28, 52, 215))
    g.text(92, 956, "公会公告", 30, fill=rgb("#ffe6a8"))
    g.text(92, 1010, "· 本周公会战报名截止周五 22:00，请提前编队。", 25, fill=rgb("#c6d8ff"), shadow=False)
    g.text(92, 1054, "· 捐献达到 300 活跃度可领取周奖励。", 25, fill=rgb("#c6d8ff"), shadow=False)
    return g
