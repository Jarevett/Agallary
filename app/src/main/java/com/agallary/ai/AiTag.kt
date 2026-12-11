package com.agallary.ai

import androidx.annotation.StringRes
import com.agallary.R
import java.util.Locale

/**
 * Agallary 2.4.0 端侧 AI 场景与特征语义标签体系（18 大类）。
 *
 * - 每张照片可同时命中多个标签并归入多个「影集」分类；
 * - [id] 为持久化数据库稳定主键；[labelRes] 指向 `strings_ai.xml` 的 10 国语言本地化名称；
 * - [matchQueryToken] 支持 10 国语言标签名与中英文常见别名检索（供 `&` 多重搜索直接复用）。
 */
enum class AiTag(
    val id: String,
    @StringRes val labelRes: Int,
    val sortOrder: Int
) {
    PORTRAIT("portrait", R.string.ai_tag_portrait, 1),
    LANDSCAPE("landscape", R.string.ai_tag_landscape, 2),
    ARCHITECTURE("architecture", R.string.ai_tag_architecture, 3),
    FOOD("food", R.string.ai_tag_food, 4),
    DRINK("drink", R.string.ai_tag_drink, 5),
    PET("pet", R.string.ai_tag_pet, 6),
    ANIMAL("animal", R.string.ai_tag_animal, 7),
    PLANT("plant", R.string.ai_tag_plant, 8),
    VEHICLE("vehicle", R.string.ai_tag_vehicle, 9),
    DOCUMENT("document", R.string.ai_tag_document, 10),
    SCREENSHOT("screenshot", R.string.ai_tag_screenshot, 11),
    NIGHT("night", R.string.ai_tag_night, 12),
    WATER("water", R.string.ai_tag_water, 13),
    SKY("sky", R.string.ai_tag_sky, 14),
    INDOOR("indoor", R.string.ai_tag_indoor, 15),
    SPORTS("sports", R.string.ai_tag_sports, 16),
    TECH("tech", R.string.ai_tag_tech, 17),
    ART("art", R.string.ai_tag_art, 18);

    companion object {
        private val byId: Map<String, AiTag> = entries.associateBy { it.id }

        /** 10 国语言本地化名称 + 高频搜索同义词映射（全部小写化） */
        private val keywordAliases: Map<AiTag, Set<String>> = mapOf(
            PORTRAIT to setOf(
                "portrait", "people", "person", "face", "selfie", "human", "man", "woman", "child", "baby",
                "人像", "人物", "人脸", "自拍", "肖像", "合影", "合照", "人", "脸", "美人", "帅哥", "宝宝",
                "ポートレート", "人物", "顔", "自撮り",
                "인물", "초상화", "사람", "셀카", "얼굴",
                "retrato", "persona", "personas", "gente", "rostro",
                "porträt", "menschen", "person", "gesicht",
                "портрет", "люди", "человек", "лицо",
                "personne", "visage",
                "بورتريه", "أشخاص", "شخص", "وجه",
                "pessoas", "pessoa"
            ),
            LANDSCAPE to setOf(
                "landscape", "scenery", "nature", "mountain", "hill", "valley", "forest", "outdoor", "view", "park",
                "风景", "自然", "山水", "山", "山峰", "森林", "户外", "风光", "景色", "草原", "田园", "日出", "日落",
                "風景", "自然", "山", "景色",
                "풍경", "자연", "산", "숲",
                "paisaje", "naturaleza", "montaña",
                "landschaft", "natur", "berg",
                "пейзаж", "природа", "горы", "лес",
                "paysage", "montagne", "forêt",
                "مناظر طبيعية", "طبيعة", "جبل",
                "paisagem", "montanha"
            ),
            ARCHITECTURE to setOf(
                "architecture", "building", "city", "street", "bridge", "tower", "castle", "temple", "church", "house",
                "建筑", "城市", "大楼", "高楼", "街道", "桥梁", "塔", "城堡", "古建", "寺庙", "房子", "教堂", "地标",
                "建築", "建物", "街", "橋",
                "건축", "건물", "도시", "다리",
                "arquitectura", "edificio", "ciudad", "puente",
                "architektur", "gebäude", "stadt", "brücke",
                "архитектура", "здание", "город", "мост",
                "bâtiment", "ville", "pont",
                "عمارة", "مباني", "مبنى", "مدينة",
                "arquitetura", "prédio", "cidade"
            ),
            FOOD to setOf(
                "food", "meal", "dish", "cuisine", "restaurant", "dinner", "lunch", "breakfast", "snack", "dessert", "cake", "pizza", "fruit", "noodle", "rice", "meat", "sushi",
                "美食", "食物", "吃的", "菜", "饭", "餐", "晚餐", "午餐", "早餐", "甜点", "蛋糕", "水果", "面", "小吃", "火锅", "烧烤", "烘焙", "料理",
                "料理", "食べ物", "グルメ", "食事", "スイーツ",
                "음식", "요리", "식사", "디저트", "맛집",
                "comida", "alimento", "plato", "postre",
                "essen", "speise", "gericht", "lebensmittel",
                "еда", "блюдо", "кухня", "десерт",
                "nourriture", "repas", "plat", "cuisine",
                "طعام", "أكل", "وجبة",
                "comida", "alimento", "refeição"
            ),
            DRINK to setOf(
                "drink", "beverage", "coffee", "tea", "wine", "beer", "cocktail", "juice", "milk", "cup", "mug", "cafe",
                "饮品", "饮料", "咖啡", "茶", "奶茶", "酒", "红酒", "啤酒", "果汁", "杯子", "喝的", "下午茶",
                "飲み物", "ドリンク", "コーヒー", "お茶", "酒",
                "음료", "커피", "차", "술", "주스",
                "bebida", "bebidas", "café", "té", "vino",
                "getränk", "getränke", "kaffee", "tee", "wein",
                "напиток", "напитки", "кофе", "чай", "вино",
                "boisson", "boissons", "café", "thé", "vin",
                "مشروبات", "مشروب", "قهوة", "شاي",
                "bebida", "bebidas", "café", "chá"
            ),
            PET to setOf(
                "pet", "pets", "dog", "cat", "puppy", "kitten", "hamster", "rabbit", "bunny",
                "宠物", "猫", "猫咪", "小猫", "喵", "狗", "狗狗", "小狗", "汪", "萌宠", "兔子", "仓鼠",
                "ペット", "犬", "猫", "いぬ", "ねこ",
                "반려동물", "강아지", "고양이", "개", "펫",
                "mascota", "mascotas", "perro", "gato",
                "haustier", "haustiere", "hund", "katze",
                "питомец", "питомцы", "собака", "кошка", "кот",
                "animal de compagnie", "chien", "chat",
                "حيوانات أليفة", "قطة", "كلب",
                "animais de estimação", "pet", "cachorro", "gato"
            ),
            ANIMAL to setOf(
                "animal", "animals", "wildlife", "bird", "fish", "insect", "butterfly", "horse", "deer", "bear", "panda", "tiger", "lion", "zoo",
                "动物", "野生动物", "鸟", "鱼", "昆虫", "蝴蝶", "马", "熊猫", "老虎", "动物园", "生物",
                "動物", "鳥", "魚", "虫",
                "동물", "새", "물고기", "곤충",
                "animal", "animales", "pájaro", "pez",
                "tier", "tiere", "vogel", "fisch",
                "животное", "животные", "птица", "рыба",
                "animaux", "oiseau", "poisson",
                "حيوانات", "حيوان", "طائر", "سمك",
                "animais", "pássaro", "peixe"
            ),
            PLANT to setOf(
                "plant", "plants", "flower", "flowers", "tree", "trees", "leaf", "leaves", "garden", "rose", "blossom", "flora", "grass", "botanical",
                "植物", "花", "花朵", "鲜花", "树", "树木", "绿植", "叶子", "花园", "盆栽", "草", "樱花", "多肉", "花卉",
                "植物", "花", "木", "葉", "桜",
                "식물", "꽃", "나무", "잎", "정원",
                "planta", "plantas", "flor", "flores", "árbol",
                "pflanze", "pflanzen", "blume", "baum",
                "растение", "растения", "цветок", "цветы", "дерево",
                "plante", "plantes", "fleur", "arbre",
                "نباتات", "نبات", "زهرة", "شجرة",
                "planta", "plantas", "flor", "árvore"
            ),
            VEHICLE to setOf(
                "vehicle", "vehicles", "transport", "car", "auto", "bus", "train", "airplane", "plane", "flight", "bike", "bicycle", "motorcycle", "ship", "boat", "traffic",
                "交通", "汽车", "车", "轿车", "火车", "高铁", "地铁", "飞机", "航班", "自行车", "单车", "摩托", "船", "轮船", "出行", "载具",
                "乗り物", "交通", "車", "電車", "飛行機", "自転車",
                "교통", "자동차", "차", "기차", "비행기", "자전거",
                "transporte", "vehículo", "coche", "auto", "tren", "avión",
                "verkehr", "fahrzeug", "auto", "zug", "flugzeug", "fahrrad",
                "транспорт", "автомобиль", "машина", "поезд", "самолёт", "самолет",
                "transport", "véhicule", "voiture", "train", "avion",
                "مركبات", "مواصلات", "سيارة", "طائرة", "قطار",
                "transporte", "veículo", "carro", "avião", "trem"
            ),
            DOCUMENT to setOf(
                "document", "documents", "doc", "text", "paper", "book", "receipt", "invoice", "bill", "note", "notes", "card", "letter", "slide", "ppt", "whiteboard", "contract", "scan",
                "文档", "文件", "文字", "纸张", "书", "书籍", "笔记", "收据", "发票", "账单", "名片", "证件", "合同", "白板", "课件", "试卷", "扫描件", "资料",
                "文書", "ドキュメント", "書類", "本", "メモ", "領収書",
                "문서", "서류", "책", "영수증", "메모", "텍스트",
                "documento", "documentos", "texto", "libro", "recibo",
                "dokument", "dokumente", "text", "buch", "beleg",
                "документ", "документы", "текст", "книга", "чек",
                "document", "documents", "texte", "livre", "reçu",
                "مستندات", "مستند", "وثيقة", "نص", "كتاب",
                "documento", "documentos", "texto", "livro"
            ),
            SCREENSHOT to setOf(
                "screenshot", "screenshots", "screen", "capture", "ui", "chat",
                "截图", "截屏", "屏幕截图", "录屏", "聊天记录",
                "スクリーンショット", "スクショ",
                "스크린샷", "캡처", "화면 캡처",
                "captura", "captura de pantalla",
                "bildschirmfoto", "screenshot",
                "скриншот", "снимок экрана",
                "capture d'écran", "capture",
                "لقطة شاشة", "لقطات شاشة",
                "captura de tela", "print"
            ),
            NIGHT to setOf(
                "night", "nightscape", "nightview", "evening", "dark", "neon", "star", "stars", "moon", "fireworks", "lantern",
                "夜景", "夜晚", "晚上", "夜间", "黑夜", "霓虹", "星空", "月亮", "烟花", "灯光", "夜市",
                "夜景", "夜", "星空", "花火",
                "야경", "밤", "별", "불꽃놀이",
                "noche", "nocturno", "nocturna",
                "nacht", "nachtaufnahme",
                "ночь", "ночной", "ночное",
                "nuit", "nocturne",
                "ليلي", "ليل", "منظر ليلي",
                "noite", "noturno"
            ),
            WATER to setOf(
                "water", "beach", "sea", "ocean", "coast", "lake", "river", "waterfall", "pool", "wave", "island", "shore",
                "水景", "水景海滩", "海滩", "海边", "大海", "海洋", "沙滩", "湖", "湖泊", "河", "河流", "瀑布", "泳池", "水", "海",
                "水辺", "海", "ビーチ", "湖", "川", "滝",
                "바다", "해변", "물", "호수", "강", "폭포",
                "agua", "playa", "mar", "océano", "lago", "río",
                "wasser", "strand", "meer", "see", "fluss",
                "вода", "пляж", "море", "озеро", "река",
                "eau", "plage", "mer", "lac", "rivière",
                "ماء", "شاطئ", "بحر", "بحيرة",
                "água", "praia", "mar", "lago"
            ),
            SKY to setOf(
                "sky", "cloud", "clouds", "sunset", "sunrise", "rainbow", "weather", "horizon", "blue sky",
                "天空", "蓝天", "云", "白云", "晚霞", "朝霞", "落日", "彩虹", "晴天", "天际",
                "空", "青空", "雲", "夕焼け",
                "하늘", "구름", "노을", "무지개",
                "cielo", "nube", "nubes", "atardecer",
                "himmel", "wolke", "wolken", "sonnenuntergang",
                "небо", "облака", "закат",
                "ciel", "nuage", "nuages",
                "سماء", "غيوم", "غروب",
                "céu", "nuvem", "nuvens"
            ),
            INDOOR to setOf(
                "indoor", "interior", "room", "home", "house", "living room", "bedroom", "kitchen", "office", "furniture", "sofa", "table", "chair", "bed", "desk", "library", "shop", "mall",
                "室内", "房间", "家居", "家", "客厅", "卧室", "厨房", "办公室", "家具", "沙发", "书房", "商场", "店铺", "餐厅", "酒店",
                "室内", "部屋", "インテリア", "家", "オフィス",
                "실내", "방", "집", "인테리어", "사무실",
                "interior", "habitación", "casa", "hogar", "oficina",
                "innenraum", "innen", "zimmer", "wohnung", "büro",
                "интерьер", "комната", "дом", "офис", "помещение",
                "intérieur", "pièce", "maison", "bureau",
                "داخلي", "غرفة", "منزل", "مكتب",
                "interior", "quarto", "casa", "escritório"
            ),
            SPORTS to setOf(
                "sports", "sport", "fitness", "gym", "ball", "football", "soccer", "basketball", "tennis", "running", "cycling", "ski", "swim", "stadium", "workout",
                "运动", "体育", "健身", "球", "足球", "篮球", "羽毛球", "网球", "跑步", "骑行", "滑雪", "游泳", "球场", "锻炼",
                "スポーツ", "運動", "フィットネス", "サッカー", "野球",
                "스포츠", "운동", "헬스", "축구", "농구",
                "deporte", "deportes", "fútbol", "gimnasio",
                "sport", "fitness", "fußball", "training",
                "спорт", "фитнес", "футбол", "баскетбол",
                "sport", "sports", "fitness", "football",
                "رياضة", "تمارين", "كرة",
                "esporte", "esportes", "futebol"
            ),
            TECH to setOf(
                "tech", "technology", "digital", "device", "gadget", "computer", "laptop", "pc", "phone", "smartphone", "camera", "keyboard", "monitor", "screen", "watch", "headphone", "electronics",
                "科技", "科技数码", "数码", "电子", "电脑", "笔记本", "手机", "相机", "键盘", "鼠标", "显示器", "耳机", "手表", "设备", "硬件", "数码产品",
                "テック", "デジタル", "パソコン", "スマホ", "カメラ", "電子機器",
                "테크", "디지털", "컴퓨터", "노트북", "스마트폰", "카메라", "전자기기",
                "tecnología", "digital", "ordenador", "computadora", "teléfono", "cámara",
                "technik", "technologie", "digital", "computer", "handy", "kamera",
                "техника", "технологии", "компьютер", "телефон", "камера", "гаджет",
                "technologie", "tech", "numérique", "ordinateur", "téléphone", "caméra",
                "تقنية", "تكنولوجيا", "رقمي", "حاسوب", "هاتف",
                "tecnologia", "digital", "computador", "celular", "câmera"
            ),
            ART to setOf(
                "art", "artwork", "painting", "drawing", "illustration", "comic", "anime", "manga", "sculpture", "statue", "museum", "gallery", "music", "instrument", "guitar", "piano", "stage", "craft", "design", "poster",
                "艺术", "绘画", "画", "插画", "漫画", "动漫", "二次元", "雕塑", "博物馆", "展览", "乐器", "吉他", "钢琴", "舞台", "设计", "海报", "手作", "书法",
                "アート", "芸術", "絵画", "イラスト", "アニメ", "漫画", "彫刻",
                "예술", "미술", "그림", "일러스트", "만화", "애니", "조각",
                "arte", "pintura", "dibujo", "ilustración", "escultura",
                "kunst", "gemälde", "zeichnung", "skulptur",
                "искусство", "живопись", "картина", "рисунок", "скульптура",
                "art", "peinture", "dessin", "sculpture",
                "فن", "فنون", "لوحة", "رسم",
                "arte", "pintura", "desenho", "escultura"
            )
        )

        fun fromId(id: String): AiTag? = byId[id.trim().lowercase(Locale.ROOT)]

        /**
         * 将用户输入的一个搜索词（例如 `&` 分割后的单个 token）解析为匹配的 AI 标签列表。
         * 支持全 10 国语言标签名、常见中文口语别名、中英文精确及前缀/包含匹配（长度 >= 2）。
         */
        fun matchQueryToken(rawToken: String): List<AiTag> {
            val token = rawToken.trim().lowercase(Locale.ROOT)
            if (token.isEmpty()) return emptyList()
            val exact = mutableListOf<AiTag>()
            val fuzzy = mutableListOf<AiTag>()
            for (tag in entries) {
                if (tag.id == token) {
                    exact.add(tag)
                    continue
                }
                val aliases = keywordAliases[tag].orEmpty()
                if (token in aliases) {
                    exact.add(tag)
                } else if (token.length >= 2) {
                    if (aliases.any { alias ->
                            (alias.length >= 2 && (alias.contains(token) || (token.length >= 3 && token.contains(alias))))
                        }
                    ) {
                        fuzzy.add(tag)
                    }
                }
            }
            return if (exact.isNotEmpty()) exact else fuzzy
        }
    }
}
