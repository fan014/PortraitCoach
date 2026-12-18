"""Small, curated rule data used by the itinerary parser.

The first week of the pilot deliberately avoids a general NER model.  The
gazetteer below covers the acceptance itineraries and a few common Chinese
travel destinations, and can be extended without changing parser code.  Place
names are matched longest-first; aliases are matched case-insensitively.
"""
from __future__ import annotations

from dataclasses import dataclass
from typing import Literal


PlaceKind = Literal["city", "attraction"]


@dataclass(frozen=True)
class PlaceDef:
    name: str
    english: tuple[str, ...]
    aliases: tuple[str, ...] = ()
    kind: PlaceKind = "attraction"
    city: str | None = None
    parent: str | None = None
    slug: str = ""

    @property
    def all_aliases(self) -> tuple[str, ...]:
        return tuple(dict.fromkeys((self.name, *self.aliases, *self.english)))


@dataclass(frozen=True)
class SceneDef:
    label: str
    english: tuple[str, ...]
    slug: str
    aliases: tuple[str, ...] = ()

    @property
    def all_aliases(self) -> tuple[str, ...]:
        return tuple(dict.fromkeys((self.label, *self.aliases, *self.english)))


def _city(name: str, english: tuple[str, ...], aliases: tuple[str, ...] = ()) -> PlaceDef:
    return PlaceDef(
        name=name,
        english=english,
        aliases=aliases,
        kind="city",
        city=None,
        parent=None,
        slug=english[0].lower().replace(" ", "-"),
    )


def _attraction(
    name: str,
    english: tuple[str, ...],
    city: str,
    *,
    aliases: tuple[str, ...] = (),
    parent: str | None = None,
    slug: str,
) -> PlaceDef:
    return PlaceDef(
        name=name,
        english=english,
        aliases=aliases,
        kind="attraction",
        city=city,
        parent=parent,
        slug=slug,
    )


PLACES: tuple[PlaceDef, ...] = (
    # Zhejiang
    _city("乌镇", ("Wuzhen", "Wuzhen Town"), ("乌镇镇",)),
    _attraction("西栅", ("Xizha", "Xizha Scenic Area"), "乌镇", aliases=("西栅景区",), slug="xizha"),
    _attraction("东栅", ("Dongzha", "Dongzha Scenic Area"), "乌镇", aliases=("东栅景区",), slug="dongzha"),
    _city("杭州", ("Hangzhou",), ("杭州市",)),
    _attraction("西湖", ("West Lake", "Xihu"), "杭州", aliases=("西湖景区", "西湖风景区"), slug="west-lake"),
    _attraction("断桥", ("Broken Bridge",), "杭州", aliases=("断桥残雪",), parent="西湖", slug="broken-bridge"),
    _attraction("雷峰塔", ("Leifeng Pagoda",), "杭州", parent="西湖", slug="leifeng-pagoda"),
    _attraction("苏堤", ("Su Causeway",), "杭州", parent="西湖", slug="su-causeway"),
    _attraction("白堤", ("Bai Causeway",), "杭州", parent="西湖", slug="bai-causeway"),
    _attraction("三潭印月", ("Three Pools Mirroring the Moon",), "杭州", parent="西湖", slug="three-pools"),
    _attraction("灵隐寺", ("Lingyin Temple",), "杭州", aliases=("灵隐",), slug="lingyin-temple"),
    _attraction("河坊街", ("Hefang Street",), "杭州", slug="hefang-street"),
    _attraction("龙井村", ("Longjing Village",), "杭州", slug="longjing-village"),
    # Jiangsu
    _city("苏州", ("Suzhou",), ("苏州市",)),
    _attraction("拙政园", ("Humble Administrator's Garden",), "苏州", slug="humble-administrators-garden"),
    _attraction("平江路", ("Pingjiang Road",), "苏州", aliases=("平江历史街区",), slug="pingjiang-road"),
    _attraction("山塘街", ("Shantang Street",), "苏州", slug="shantang-street"),
    _attraction("留园", ("Lingering Garden",), "苏州", slug="lingering-garden"),
    _attraction("狮子林", ("Lion Grove Garden",), "苏州", slug="lion-grove-garden"),
    _attraction("苏州博物馆", ("Suzhou Museum",), "苏州", aliases=("苏博",), slug="suzhou-museum"),
    _attraction("周庄", ("Zhouzhuang",), "苏州", slug="zhouzhuang"),
    _attraction("同里", ("Tongli",), "苏州", slug="tongli"),
    _city("南京", ("Nanjing",), ("南京市",)),
    _attraction("夫子庙", ("Confucius Temple", "Fuzimiao"), "南京", slug="confucius-temple"),
    _attraction("秦淮河", ("Qinhuai River",), "南京", slug="qinhuai-river"),
    _attraction("中山陵", ("Sun Yat-sen Mausoleum",), "南京", slug="sun-yat-sen-mausoleum"),
    _attraction("老门东", ("Laomendong",), "南京", slug="laomendong"),
    # Shanghai
    _city("上海", ("Shanghai",), ("上海市",)),
    _attraction("外滩", ("The Bund",), "上海", slug="the-bund"),
    _attraction("武康路", ("Wukang Road",), "上海", slug="wukang-road"),
    _attraction("豫园", ("Yu Garden",), "上海", slug="yu-garden"),
    _attraction("田子坊", ("Tianzifang",), "上海", slug="tianzifang"),
    _attraction("朱家角", ("Zhujiajiao",), "上海", slug="zhujiajiao"),
    _attraction("迪士尼", ("Shanghai Disneyland",), "上海", aliases=("迪士尼乐园",), slug="disneyland"),
    # Beijing
    _city("北京", ("Beijing",), ("北京市",)),
    _attraction("故宫", ("Forbidden City", "Palace Museum"), "北京", aliases=("故宫博物院", "紫禁城"), slug="forbidden-city"),
    _attraction("天坛", ("Temple of Heaven",), "北京", slug="temple-of-heaven"),
    _attraction("颐和园", ("Summer Palace",), "北京", slug="summer-palace"),
    _attraction("什刹海", ("Shichahai",), "北京", slug="shichahai"),
    _attraction("南锣鼓巷", ("Nanluoguxiang",), "北京", slug="nanluoguxiang"),
    _attraction("长城", ("Great Wall",), "北京", aliases=("八达岭长城",), slug="great-wall"),
    _attraction("天安门", ("Tiananmen",), "北京", slug="tiananmen"),
    _attraction("三里屯", ("Sanlitun",), "北京", slug="sanlitun"),
    # Sichuan / Chongqing
    _city("成都", ("Chengdu",), ("成都市",)),
    _attraction("宽窄巷子", ("Kuanzhai Alley",), "成都", slug="kuanzhai-alley"),
    _attraction("锦里", ("Jinli",), "成都", slug="jinli"),
    _attraction("武侯祠", ("Wuhou Shrine",), "成都", slug="wuhou-shrine"),
    _attraction("杜甫草堂", ("Du Fu Thatched Cottage",), "成都", slug="du-fu-thatched-cottage"),
    _attraction("熊猫基地", ("Chengdu Panda Base",), "成都", aliases=("大熊猫繁育研究基地",), slug="panda-base"),
    _city("重庆", ("Chongqing",), ("重庆市",)),
    _attraction("洪崖洞", ("Hongyadong",), "重庆", slug="hongyadong"),
    _attraction("解放碑", ("Jiefangbei",), "重庆", slug="jiefangbei"),
    _attraction("磁器口", ("Ciqikou",), "重庆", slug="ciqikou"),
    _attraction("长江索道", ("Yangtze River Cableway",), "重庆", slug="yangtze-cableway"),
    # Fujian / Guangdong / Hainan
    _city("厦门", ("Xiamen",), ("厦门市",)),
    _attraction("鼓浪屿", ("Gulangyu",), "厦门", slug="gulangyu"),
    _attraction("曾厝垵", ("Zengcuoan",), "厦门", slug="zengcuoan"),
    _attraction("环岛路", ("Huandao Road",), "厦门", slug="huandao-road"),
    _attraction("沙坡尾", ("Shapowei",), "厦门", slug="shapowei"),
    _city("三亚", ("Sanya",), ("三亚市",)),
    _attraction("亚龙湾", ("Yalong Bay",), "三亚", slug="yalong-bay"),
    _attraction("天涯海角", ("Tianya Haijiao",), "三亚", slug="tianya-haijiao"),
    _attraction("蜈支洲岛", ("Wuzhizhou Island",), "三亚", slug="wuzhizhou-island"),
    _city("桂林", ("Guilin",), ("桂林市",)),
    _attraction("漓江", ("Li River",), "桂林", slug="li-river"),
    _attraction("阳朔", ("Yangshuo",), "桂林", slug="yangshuo"),
    _attraction("西街", ("West Street Yangshuo",), "桂林", aliases=("阳朔西街",), slug="west-street-yangshuo"),
    _attraction("遇龙河", ("Yulong River",), "桂林", slug="yulong-river"),
    _city("青岛", ("Qingdao",), ("青岛市",)),
    _attraction("栈桥", ("Zhanqiao Pier",), "青岛", slug="zhanqiao-pier"),
    _attraction("八大关", ("Badaguan",), "青岛", slug="badaguan"),
    _attraction("小麦岛", ("Xiaomaidao",), "青岛", slug="xiaomaidao"),
    _attraction("五四广场", ("May Fourth Square",), "青岛", slug="may-fourth-square"),
    # Yunnan
    _city("大理", ("Dali",), ("大理市",)),
    _attraction("洱海", ("Erhai Lake",), "大理", slug="erhai-lake"),
    _attraction("大理古城", ("Dali Ancient City",), "大理", slug="dali-ancient-city"),
    _attraction("双廊", ("Shuanglang",), "大理", slug="shuanglang"),
    _attraction("喜洲", ("Xizhou",), "大理", slug="xizhou"),
    _city("丽江", ("Lijiang",), ("丽江市",)),
    _attraction("丽江古城", ("Lijiang Old Town",), "丽江", slug="lijiang-old-town"),
    _attraction("束河古镇", ("Shuhe Ancient Town",), "丽江", slug="shuhe-ancient-town"),
    _attraction("玉龙雪山", ("Jade Dragon Snow Mountain",), "丽江", slug="jade-dragon-snow-mountain"),
    # Shaanxi
    _city("西安", ("Xi'an", "Xian"), ("西安市",)),
    _attraction("大雁塔", ("Giant Wild Goose Pagoda",), "西安", slug="giant-wild-goose-pagoda"),
    _attraction("回民街", ("Muslim Quarter",), "西安", slug="muslim-quarter"),
    _attraction("西安城墙", ("Xi'an City Wall",), "西安", aliases=("城墙",), slug="xian-city-wall"),
    _attraction("钟楼", ("Bell Tower of Xi'an",), "西安", slug="xian-bell-tower"),
)


SCENES: tuple[SceneDef, ...] = (
    SceneDef("临水", ("waterside", "riverfront", "lakeside"), "waterside", (
        "河边", "河畔", "水边", "水岸", "溪边", "湖畔", "湖边", "江边", "海边", "池边",
        "水乡", "沿河", "河岸", "临水",
    )),
    SceneDef("栏杆", ("railing", "balustrade"), "railing", ("栏杆", "护栏", "围栏", "扶手")),
    SceneDef("桥", ("bridge",), "bridge", ("桥上", "桥边", "桥头", "石桥", "小桥", "拱桥", "桥")),
    SceneDef("巷道", ("alley", "lane"), "alley", (
        "巷道", "小巷", "巷子", "古巷", "街巷", "胡同", "弄堂",
    )),
    SceneDef("街道", ("street",), "street", ("街道", "街头", "老街", "步行街", "街上")),
    SceneDef("门前", ("doorway", "door"), "doorway", (
        "门前", "门口", "门边", "门洞", "大门前",
    )),
    SceneDef("窗边", ("window",), "window", ("窗边", "窗前", "窗户", "窗台")),
    SceneDef("檐廊", ("eaves", "corridor", "veranda"), "eaves", (
        "屋檐", "檐下", "檐廊", "廊下", "长廊", "走廊", "回廊",
    )),
    SceneDef("树下", ("tree",), "tree", ("树下", "树旁", "大树下")),
    SceneDef("草地", ("meadow", "flower field"), "meadow", (
        "草坪", "草地", "草丛", "花丛", "花田",
    )),
    SceneDef("庭院", ("courtyard", "garden"), "courtyard", (
        "庭院", "院子", "院落", "园林", "花园",
    )),
    SceneDef("台阶", ("stairs", "steps"), "stairs", ("台阶", "阶梯", "楼梯", "石阶")),
    SceneDef("露台", ("terrace", "balcony"), "terrace", ("露台", "观景台", "阳台", "天台")),
    SceneDef("寺庙", ("temple",), "temple", ("寺庙", "寺院", "大殿", "香炉", "佛塔")),
    SceneDef("山", ("mountain",), "mountain", ("山顶", "山上", "山间", "山路", "山脚")),
    SceneDef("沙滩", ("beach",), "beach", ("沙滩", "海滩", "沙地")),
    SceneDef("夜景", ("night",), "night", ("夜景", "夜晚", "夜色", "灯光")),
)


# Chinese style words used in itineraries, mapped to a useful English query term.
STYLE_ENGLISH: dict[str, str] = {
    "自然": "natural",
    "温柔": "gentle",
    "清新": "fresh",
    "文艺": "artistic",
    "复古": "vintage",
    "胶片": "film",
    "日系": "japanese style",
    "韩系": "korean style",
    "甜美": "sweet",
    "简约": "minimal",
    "高级": "elegant",
    "氛围": "atmospheric",
    "法式": "french style",
    "田园": "pastoral",
    "森系": "forest style",
    "酷": "cool",
    "时尚": "fashion",
}


SHOT_ENGLISH: dict[str, str] = {
    "any": "",
    "full_body": "full body",
    "half_body": "half body",
}

SHOT_CHINESE: dict[str, str] = {
    "any": "",
    "full_body": "全身",
    "half_body": "半身",
}


PLACE_BY_NAME: dict[str, PlaceDef] = {p.name: p for p in PLACES}
CITY_BY_NAME: dict[str, PlaceDef] = {p.name: p for p in PLACES if p.kind == "city"}
SCENE_BY_LABEL: dict[str, SceneDef] = {s.label: s for s in SCENES}
