package app.ugoiragif;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 從 pixiv 標籤猜「角色」（相簿資料夾用）。
 * 優先參考 pixiv 百科事典（pixpedia）對標籤的說明：第一句寫「登場人物」「サーヴァント」「バーチャルライバー」
 * 的就是角色；寫「〜のこと」「総称」「タグ」「カップリング」的就不是。查不到說明才用下面的規則猜。
 * pixiv 沒有標明哪個標籤是角色，所以用規則打分數：
 * - 你之前選過的角色標籤：一定優先
 * - 「名字(作品)」這種格式（例：刃(スターレイル)）：幾乎一定是角色
 * - 沒有翻譯的日文／中文短標籤：可能是角色
 * - 有翻譯的一般詞（例：おっぱい〔歐派〕）、英文縮寫（FGO）、原作名、users入り 之類：不是角色
 * 這個類別只用純 Java，方便在電腦上測試。
 */
final class CharacterGuesser {

    static final class Tag {
        final String name;
        final String translation; // 可能為空字串

        Tag(String name, String translation) {
            this.name = name == null ? "" : name.trim();
            this.translation = translation == null ? "" : translation.trim();
        }
    }

    private static final Set<String> NOT_CHARACTER = new HashSet<>(Arrays.asList(
            "オリジナル", "創作", "原創", "原创", "R-18", "R-18G", "R18", "R-15", "女の子", "男の子", "少女", "少年",
            "落書き", "らくがき", "漫画", "マンガ", "イラスト", "仕事絵", "百合", "BL", "腐向け", "NL", "擬人化",
            "ケモノ", "獣人", "背景", "風景", "模写", "ファンアート", "合同誌", "新刊", "表紙", "ラフ", "練習", "線画",
            "厚塗り", "AI生成", "AIイラスト", "AI", "ゆるい", "かわいい", "可愛い", "女体化", "男体化", "創作男女",
            "創作女子", "創作男子", "一次創作", "二次創作", "ドット絵", "pixelart", "うちの子", "オリキャラ", "VOCALOID",
            "ボカロ", "コスプレ", "水着", "制服", "メイド", "ロリ", "ショタ", "巨乳", "貧乳", "おっぱい", "尻", "脚",
            "ふともも", "黒髪", "金髪", "銀髪", "白髪", "ツインテール", "ポニーテール", "猫耳", "獣耳", "眼鏡", "メガネ"));
    private static final Set<String> ORIGINAL = new HashSet<>(Arrays.asList(
            "オリジナル", "創作", "原創", "原创", "一次創作", "創作男女", "創作女子", "創作男子", "うちの子", "オリキャラ"));
    private static final Pattern NOT_CHARACTER_PART = Pattern.compile(
            "users入り|入り$|誕生祭|生誕祭|お絵描き|一本勝負|版深夜|企画|部門|コンテスト|まとめ|ログ$|イラスト|漫画|#");
    /** 名字(作品) 或 名字（作品） */
    private static final Pattern NAME_WITH_WORK = Pattern.compile("^[^()（）]{1,20}[(（][^()（）]{1,25}[)）]$");
    /** 翻譯是「Name (Work)」格式，例：Blade (Star Rail) */
    private static final Pattern TRANSLATION_NAME_WITH_WORK =
            Pattern.compile("^[^()!?！？]{1,30}\\s?\\([^()!?！？]{1,30}\\)$");
    private static final Pattern CJK = Pattern.compile("[\\u3040-\\u30ff\\u3400-\\u9fff\\uf900-\\ufaff]");
    private static final Pattern ASCII_ONLY = Pattern.compile("^[\\x20-\\x7e]+$");

    /** 百科事典第一句：像角色 */
    private static final Pattern ABSTRACT_CHARACTER = Pattern.compile(
            "登場人物|登場キャラクター|登場する(キャラクター|サーヴァント|モンスター)|のキャラクター|キャラクターである"
                    + "|キャラクター$|サーヴァント|バーチャルライバー|VTuber|主人公|ヒロイン|に登場する");
    /** 百科事典第一句：不是角色（一般詞、統稱、標籤說明、配對、別名說明等） */
    private static final Pattern ABSTRACT_NOT_CHARACTER = Pattern.compile(
            "こと$|ことである|総称|タグ|カップリング|表記揺れ|略称|呼称|楽曲|陣営|兵器|武器|用語|アイテム|組織|地名|場所|の一つ$");
    /** 別名說明（中文名、英文名）：還是角色，但分數低一點，優先用正式名稱 */
    private static final Pattern ABSTRACT_ALIAS = Pattern.compile("中国語|中国字|英語|英字|表記|名$|名。");

    /** 依百科事典說明判斷：TRUE＝角色、FALSE＝不是、null＝沒有說明 */
    static Boolean classifyAbstract(String abs) {
        if (abs == null) return null;
        String a = abs.replace("\r", "").trim();
        if (a.isEmpty()) return null;
        int dot = a.indexOf('。');
        String first = (dot >= 0 ? a.substring(0, dot) : a.split("\n")[0]).trim();
        if (ABSTRACT_NOT_CHARACTER.matcher(first).find()) return Boolean.FALSE;
        return ABSTRACT_CHARACTER.matcher(first).find() ? Boolean.TRUE : Boolean.FALSE;
    }

    static boolean isAliasAbstract(String abs) {
        if (abs == null) return false;
        int dot = abs.indexOf('。');
        String first = dot >= 0 ? abs.substring(0, dot) : abs;
        return ABSTRACT_ALIAS.matcher(first).find();
    }

    /** 標籤 → 百科事典說明（查不到回傳 null）；在 App 裡由網路＋快取提供 */
    interface AbstractLookup {
        String get(String tag);
    }

    /** 這個標籤值不值得去查百科事典（排除明顯不是角色的，減少網路請求） */
    static boolean worthLookup(Tag t, boolean original) {
        String n = t.name;
        if (n.isEmpty() || original) return false;
        if (NOT_CHARACTER.contains(n) || NOT_CHARACTER_PART.matcher(n).find()) return false;
        return !ASCII_ONLY.matcher(n).matches();
    }

    static boolean isOriginal(List<Tag> tags) {
        if (tags == null) return false;
        for (Tag t : tags) if (ORIGINAL.contains(t.name)) return true;
        return false;
    }

    /**
     * @param known    你之前選過的角色標籤
     * @param rejected 被你改掉、不是角色的標籤
     * @return 角色標籤；猜不到回傳 null（檔案直接放作者資料夾）
     */
    static String guess(List<Tag> tags, Set<String> known, Set<String> rejected) {
        return guess(tags, known, rejected, null);
    }

    /** 多個角色時取第一個：你選過的 → 明確的角色 → 可能的角色 */
    static String guess(List<Tag> tags, Set<String> known, Set<String> rejected, AbstractLookup lookup) {
        if (tags == null || tags.isEmpty()) return null;
        boolean original = isOriginal(tags);
        int[] scores = new int[tags.size()];
        for (int i = 0; i < tags.size(); i++) scores[i] = score(tags.get(i), i, known, rejected, original, lookup);
        for (int tier : new int[]{100, 45, 20}) {
            for (int i = 0; i < tags.size(); i++) if (scores[i] >= tier) return tags.get(i).name;
        }
        return null;
    }

    private static int score(Tag t, int index, Set<String> known, Set<String> rejected, boolean original,
                             AbstractLookup lookup) {
        String n = t.name;
        if (n.isEmpty()) return 0;
        if (known != null && known.contains(n)) return 100;
        if (rejected != null && rejected.contains(n)) return 0;
        if (NOT_CHARACTER.contains(n) || NOT_CHARACTER.contains(n.toLowerCase(Locale.ROOT))) return 0;
        if (NOT_CHARACTER_PART.matcher(n).find()) return 0;
        // 原創作品很少用角色標籤（例如「ラテ」「特盛り(猫含む)」都是描述），只認你選過的角色
        if (original) return 0;

        // pixiv 百科事典有說明就以它為準；沒有說明的標籤多半是自訂或描述用標籤，
        // 只接受「名字(作品)」這種明確的角色格式
        if (lookup != null && worthLookup(t, false)) {
            String abs = lookup.get(n);
            Boolean c = classifyAbstract(abs);
            if (c != null) {
                if (!c) return 0;
                return isAliasAbstract(abs) ? 45 : 60;
            }
            if (NAME_WITH_WORK.matcher(n).matches()) return 50;
            if (TRANSLATION_NAME_WITH_WORK.matcher(t.translation).matches()) return 45;
            return 0;
        }

        if (NAME_WITH_WORK.matcher(n).matches()) return 50;
        if (TRANSLATION_NAME_WITH_WORK.matcher(t.translation).matches()) return 45;
        if (!t.translation.isEmpty()) return 0;          // 有翻譯的多半是一般詞或原作名
        if (ASCII_ONLY.matcher(n).matches()) return 0;   // FGO、HonkaiStarRail 之類
        if (!CJK.matcher(n).find()) return 0;
        int len = n.codePointCount(0, n.length());
        if (len < 2 || len > 15 || n.contains(" ") || n.contains("　")) return 0;
        return index == 0 ? 10 : 20;                     // 第一個標籤通常是原作名
    }
}
