/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AlbumWorkRelationsTest.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
 
package org.oxycblt.auxio.detail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.webdav.doujin.DoujinCharacter
import org.oxycblt.auxio.webdav.doujin.DoujinMeta
import org.oxycblt.auxio.webdav.doujin.DoujinSection
import org.oxycblt.auxio.webdav.doujin.DoujinSectionKind
import org.oxycblt.auxio.webdav.doujin.parseDoujinJson

class AlbumWorkRelationsTest {
    private fun work(id: String, body: String, profile: String = "・名字 : 村前 巳春"): DoujinMeta =
        requireNotNull(
                parseDoujinJson(
                    """{"product_id":"$id","orig_circle":"monoBlue","orig_circle_id":"RG25146"}"""
                )
            )
            .copy(
                sections =
                    listOf(
                        DoujinSection(DoujinSectionKind.STORY, "作品介绍", body),
                        DoujinSection(DoujinSectionKind.CAST, "人物", profile),
                    )
            )

    private val original = work("RJ325847", "※本作品与「温泉旅館・紫月園 (RJ255760)」内容重复。")
    private val revisit =
        work(
            "RJ340365",
            "这是前作「温泉旅馆·紫月园～治愈与色色的特别套餐～」的续篇。\nhttps://www.dlsite.com/girls/work/=/product_id/RJ325847.html",
        )
    private val love =
        work(
            "RJ426195",
            "「温泉旅館・紫月園～癒やしとえっちのスペシャルプラン～」シリーズの4作目となります。\nhttps://www.dlsite.com/girls/work/=/product_id/RJ255760.html",
            "・名前 : 村前 巳春(むらさき　みはる)",
        )
    private val fifth = work("RJ01059221", "这是《温泉旅店·紫月园》系列第五作。", "・姓名：村前 巳春（Murasaki Miharu）")
    private val sixth = work("RJ01199229", "这是「温泉旅馆・紫月园」系列的第六部。", "・名字 : 村前 巳春(Murasaki　Miharu)")

    @Test
    fun extractsNamedFieldsFromChineseAndJapaneseProfiles() {
        for (work in listOf(original, revisit, love, fifth, sixth)) {
            assertEquals(work.productId, listOf("村前 巳春"), work.albumCharacterNames)
        }
    }

    @Test
    fun extractsProfileEmbeddedInsideCurrentAlbumsStory() {
        val embedded =
            original.copy(
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.STORY,
                            "作品紹介",
                            "悄然伫立在某温泉街一隅的旅馆——紫月园。\n---------人物简介---------\n・名字 : 村前 巳春\n・年龄 : 28\n・性別 : 男\n・生日 : 5月12日\n・其他\n虽然本人不是故意的，但笑起来有点像蛇。\n----------------------\n～菜单～\n01.欢迎来到紫月园",
                        )
                    )
            )
        assertEquals(listOf("村前 巳春"), embedded.albumCharacterNames)
        assertEquals(DoujinSectionKind.CAST, embedded.albumIntroduction?.kind)
        assertTrue(embedded.albumIntroduction!!.text.startsWith("・名字 : 村前 巳春"))
        assertFalse(embedded.albumIntroduction!!.text.contains("欢迎来到"))
    }

    @Test
    fun unmarkedStoryOrCreditNameDoesNotBecomeACharacter() {
        val value =
            original.copy(
                sections =
                    listOf(
                        DoujinSection(DoujinSectionKind.STORY, "故事", "名字：某个例子\nCV：一条ひらめ"),
                        DoujinSection(DoujinSectionKind.CREDIT, "制作", "姓名：一条ひらめ"),
                    )
            )
        assertTrue(value.albumCharacterNames.isEmpty())
    }

    @Test
    fun extractsCharacterSheetThePageNeverMarked() {
        val blob =
            original.copy(
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.OTHER,
                            "",
                            "トラック 8 「幸せへの卒業」\n※トラックリスト、台詞内容は変更になる場合があります。ご了承ください。\n【キャラクター】\n名前 :都筑 家政（つづき いえまさ）\n年齢 :20歳\n誕生日:1月17日\n身長 :178cm\n■あなた\n家政の通う大学に今年から入学することになった。",
                        )
                    )
            )
        assertEquals(listOf("都筑 家政"), blob.albumCharacterNames)
        assertEquals(DoujinSectionKind.OTHER, blob.albumIntroduction?.kind)
    }

    @Test
    fun extractsEverySheetOfAMultiCharacterWorkAndReadsFullWidthSpacing() {
        val twins =
            original.copy(
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.OTHER,
                            "",
                            "【双子の兄】\n名前:蒼井　誠也(アオイ　セイヤ)\n年齢:18歳\n【双子の弟】\n名前:蒼井　悠希(アオイ　ユウキ)\n年齢:18歳",
                        )
                    )
            )
        assertEquals(listOf("蒼井 誠也", "蒼井 悠希"), twins.albumCharacterNames)
        val annotated =
            original.copy(
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.OTHER,
                            "",
                            "■名前:黒沢　燈也　(くろさわとうや)\n■身長:173cm ■職業:カフェ店員",
                        )
                    )
            )
        assertEquals(listOf("黒沢 燈也"), annotated.albumCharacterNames)
        val withCredit =
            original.copy(
                sections =
                    listOf(DoujinSection(DoujinSectionKind.OTHER, "", "名前:朝木 康貴<cv:夜乃かずお>\n年齢:23歳"))
            )
        assertEquals(listOf("朝木 康貴"), withCredit.albumCharacterNames)
    }

    @Test
    fun retainsSuppliedCharacterNames() {
        assertEquals(
            listOf("手动角色名"),
            original.copy(castNames = listOf("手动角色名")).albumCharacterNames,
        )
    }

    @Test
    fun extractsSheetEntryNamesWithoutANameField() {
        val sheet =
            original.copy(
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.CAST,
                            "登場人物",
                            "犬谷るう (CV: 陸 智希)\n23歳。身長174cm。\nワンコ系獣人の執事。新米だが努力が認められてあなたの専属となった。",
                        )
                    )
            )
        assertEquals(listOf("犬谷るう"), sheet.albumCharacterNames)
        val twoEntries =
            original.copy(
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.CAST,
                            "登场人物",
                            "・秋倉敬　(CV.一夜愛)\n26歳\n\n・尾崎竜斗\n25歳\n以财阀千金身分转生到乙女游戏世界的玲子。",
                        )
                    )
            )
        assertEquals(listOf("秋倉敬", "尾崎竜斗"), twoEntries.albumCharacterNames)
    }

    @Test
    fun keepsFieldBasedSheetsAndRejectsCreditAndFileListHeads() {
        val withFields =
            original.copy(
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.CAST,
                            "キャラクター",
                            "柊しゅうま\n名前 :都筑 家政（つづき いえまさ）\n年齢 :20歳",
                        )
                    )
            )
        assertEquals(listOf("都筑 家政"), withFields.albumCharacterNames)
        for (body in
            listOf(
                "00_Darling\n01_365分の364\nMP3",
                "三橋渡様 [部下役 : 三輪]\nKU-100によるバイノーラル&スタジオ収録",
                "キャスト ᯤ 六条銀\n19:00",
                "悪夢は繰り返される――狂愛、再び。\n★最高音質で蘇る夢淵シリーズ原点のリメイク版!★",
                "あなた\n23歳。身長174cm。",
                "あなたの義理のお兄ちゃん\n18歳",
            )) {
            val block =
                original.copy(
                    sections = listOf(DoujinSection(DoujinSectionKind.CAST, "キャラクター", body))
                )
            assertTrue(body, block.albumCharacterNames.isEmpty())
        }
    }

    /**
     * Real pages that give the cast without a 名前 field, a blank line between entries, or a section
     * the crawler recognised as a sheet: the name is only tied to the voice actor next to it.
     */
    @Test
    fun extractsEntryNamesBoundToTheirVoiceActorEvenWithoutASectionHeading() {
        val cases =
            listOf(
                // RJ01294643: an unrecognised block, and the same name inside the staff list.
                DoujinSection(
                    DoujinSectionKind.OTHER,
                    "【本作的童帝男子是…?】",
                    "两国景光(四股名『光龙长船』)\nCV:羽柴礼\n他是你的男友,是一名力士。\n极度自律,除了相扑对其他事几乎毫无兴趣。\n●解说员饰演者:工藤 玲司",
                ) to listOf("两国景光"),
                // RJ01123908: one entry after another with no blank line, the heroine left unnamed.
                DoujinSection(
                    DoujinSectionKind.OTHER,
                    "",
                    "角色介绍\n▼柳井健人\nCV：一条ひらめ\n年龄：21岁，大学四年级，住在地方城市\n是你母亲再婚后的义弟。\n▼女主角（你）\n年龄：28岁，已经工作6年，担任接待事务",
                ) to listOf("柳井健人"),
                // RJ01133312: the title opens the block and the credit list closes it.
                DoujinSection(
                    DoujinSectionKind.CAST,
                    "",
                    "『XXXPrince～Briar Rose』\n――あなたとは婚約者だった。\n隣国の王子様と婚約関係にあった『あなた』。\n◆シスル (CV.ぺけ丸)\n　王国の次男だったが、兄が戦争で亡くなったため王位継承者となり、\n◆トラックリスト\nTrack1. プロローグ　02:03\n約83分/SE、BGMあり\nCV:ぺけ丸(@TeaM0928)\nシナリオ:千崎郁未(@chizaki193)\n企画/制作:DuoSideS ( http://duosides.com )",
                ) to listOf("シスル"),
                // RJ01134796: 主人公 is a role label, not the name that follows it.
                DoujinSection(
                    DoujinSectionKind.CAST,
                    "登場キャラクター",
                    "・ヒロイン(アナタ)\n　関東近郊某県のマンションに一人暮らし。輸入家具店勤務。夢は自分のお店を持つ事。\n　　　\n・主人公…菅田 隼也人(すがた はやと)\n　長身・イケメン・高学歴。見た目とスペックで女性が寄って来るが、",
                ) to listOf("菅田 隼也人"),
                // RJ01438200 and RJ434480: the reading is bracketed after the name.
                DoujinSection(
                    DoujinSectionKind.CAST,
                    "キャラクター紹介",
                    "平林 岳　≪ひらばやし　たける≫\nCV:主水Ash\n・年齢:20 代半ば\n・身長 183 cm　\n♠自由奔放な生き方をしている男性。\n≪ヒロインはあなたです≫\n♡社会人",
                ) to listOf("平林 岳"),
                DoujinSection(
                    DoujinSectionKind.CAST,
                    "○キャラクター○",
                    "青木星羅{あおき せいら}\nスタイリストデビューを果たしたばかりの新人美容師。\nとにかく経験を積みたいので、毎晩店に残って練習三昧。\nあなた\nやり手のキャリアウーマン。",
                ) to listOf("青木星羅"),
                // RJ01352507: the cast hides in the credit list at the tail of a track block.
                DoujinSection(
                    DoujinSectionKind.OTHER,
                    "",
                    "◢Track 3「哥哥色色的直播」(6:33)\n在敏感度非常高的状态下被放置不理……隔壁的房间里哥哥(小嫉)的直播开始了。你慌忙打开了手机的直播画面。\n・为什么要吃醋呢?已经不会对其他男人移情别恋了吧?为了确认,执着地舔耳。\nX➡https://x.com/circle_chupa\n〇演出\n枷 嫉实 配音:猿飞总司\n〇剧本\n猫又MISA\nhttps://x.com/nekomata_misa",
                ) to listOf("枷 嫉实"),
            )
        for ((section, expected) in cases) {
            val work = original.copy(sections = listOf(section))
            assertEquals(
                section.heading + "/" + section.text.take(20),
                expected,
                work.albumCharacterNames,
            )
        }
    }

    /**
     * BJ183495: one continuous story block without a single blank line, where the cast hides under
     * a 「◇人物紹介」 heading and the entry opens directly below it.
     */
    @Test
    fun extractsTheEntryOpeningUnderAProfileHeadingInAnUnbrokenPage() {
        val page =
            original.copy(
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.OTHER,
                            "",
                            "全編バイノーラル録音で臨場感たっぷり。\nキャラクターデザイン・イラスト：pinkroll\n企画・原案・プロデュース：NiNO\n▼本能の果実 Ver.2.0 上司と部下のイケない関係編\n◇人物紹介\n河嶋 隆則（かわしま たかのり）\nヒロイン直属の上司。彼に誘われ関係を持って以来、度々事に及んでいるがそれ以上の進展はない。\n飄々としていて、何を考えているのか真意が読み取りづらい。\n◇聴きどころ\n飄々として真意の読めない彼の奥に隠れた感情とは……?\n◇トラックリスト\n1、オフィスの秘め事\n2、医者と患者",
                        )
                    )
            )
        assertEquals(listOf("河嶋 隆則"), page.albumCharacterNames)
        assertEquals(DoujinSectionKind.CAST, page.albumIntroduction?.kind)
        // RJ01235075: a bonus list that names one of its own items 角色简介 must not read the next
        // item.
        val bonus =
            original.copy(
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.OTHER,
                            "●下载优惠",
                            "◆下载优惠◆\n100DL\n两个人隐藏的秘密是……?\n角色简介\n高清封面插图\n200DL\n以访谈形式介绍古宫&大石的真实想法!",
                        )
                    )
            )
        assertTrue(bonus.albumCharacterNames.joinToString(), bonus.albumCharacterNames.isEmpty())
    }

    /**
     * Real sheets the crawler either mislabels or writes without a colon: a cast heading inside the
     * body (RJ01024254/RJ01022320/RJ277348), a 名前 field that shares its line with the next field
     * (RJ01205732), a sheet whose fields are separated by slashes inside a track block
     * (RJ01452728), and a sheet whose name line is followed by furigana before the next field
     * (RJ01422838).
     */
    @Test
    fun extractsSheetsWithoutAColonOrASectionTheCrawlerMarked() {
        val cases =
            listOf(
                DoujinSection(DoujinSectionKind.OTHER, "", "■登场人物■\n塞尔凯（正绪）\n而且还是大小姐身边的路人角色！执事！") to
                    listOf("塞尔凯"),
                DoujinSection(DoujinSectionKind.OTHER, "", "▼出场角色\n鹭原 凉太\n你的青梅竹马，同时也是你上司的儿子。") to
                    listOf("鹭原 凉太"),
                DoujinSection(
                    DoujinSectionKind.OTHER,
                    "",
                    "◆◆角色设定◆◆\n●水科光辉(Mizushina Kouki)●\n186cm，是负责你的前辈。",
                ) to listOf("水科光辉"),
                DoujinSection(
                    DoujinSectionKind.CAST,
                    "キャラクター",
                    "◆名前:銀太　源氏名:銀(しろがね)\n◆職業:獣人のみの遊廓、牙原のNo.1花魁",
                ) to listOf("銀太"),
                DoujinSection(
                    DoujinSectionKind.TRACKS,
                    "◤◢◤キャラクター/ストーリー/トラック◢◤◢",
                    "◤◢◤キャラクター紹介♂◢◤◢\n名前/松ヶ屋　弥生(まつがや　やよい)\n年齢:26\n身長:187cm",
                ) to listOf("松ヶ屋 弥生"),
                DoujinSection(
                    DoujinSectionKind.OTHER,
                    "◤◢◤※この男危険です!!!◢◤◢",
                    "⚠︎元カレ⚠︎\n名前:雨宮 匡梧\n　 (あまみや きょうご)\n職業:\nフリーランスの空間デザイナー\n身長:178cm",
                ) to listOf("雨宮 匡梧"),
            )
        for ((section, expected) in cases) {
            val work = original.copy(sections = listOf(section))
            assertEquals(
                section.heading + "/" + section.text.take(20),
                expected,
                work.albumCharacterNames,
            )
        }
        // A bar owner listed under 【角色】 is a role, the same as バーテンダー would be.
        val role =
            original.copy(
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.OTHER,
                            "",
                            "【角色】\n·老板\n矗立在并不繁华的街道的酒吧·Goetia的老板。",
                        )
                    )
            )
        assertTrue(role.albumCharacterNames.joinToString(), role.albumCharacterNames.isEmpty())
    }

    /**
     * RJ01266970 writes 「■名前 蓮」 with a space instead of a colon and a one character name, which is
     * still the cast; 「現年齢CV:」 and 「你（无CV）」 are a field fragment and the listener, not names.
     */
    @Test
    fun allowsSingleCharacterNamesButNotFieldFragmentsOrTheListener() {
        val single =
            original.copy(
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.CAST,
                            "",
                            "■名前 蓮\n■職業 教師\n先生の一面を持つ蓮(40)の初めてのテ〇ガスピナーを使ったオナニー作品です。",
                        )
                    )
            )
        assertEquals(listOf("蓮"), single.albumCharacterNames)
        val dog =
            original.copy(
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.OTHER,
                            "犬<獣人>について",
                            "<自己紹介>\n名前:犬<cv:犬超 麗音>\n年齢:2歳<27歳>\n身長:100cm<191cm>",
                        )
                    )
            )
        assertEquals(listOf("犬"), dog.albumCharacterNames)
        for (body in listOf("現年齢CV:三橋渡 様\n少年CV:乃木悠星 様", "你（无CV）\n大二学生。 与拓海就读于同一所大学。")) {
            val block =
                original.copy(
                    sections = listOf(DoujinSection(DoujinSectionKind.CAST, "キャラクター", body))
                )
            assertTrue(body, block.albumCharacterNames.isEmpty())
        }
    }

    /**
     * RJ01070907/RJ01126753/RJ01500870/RJ01454253 write the reading beside the name with no
     * brackets, and RJ01375109 lists 蒼井 誠也 in one block and 蒼井誠也 in another.
     */
    @Test
    fun dropsAnUnbracketedReadingAndNeverListsTheSameNameTwice() {
        for ((line, expected) in
            listOf(
                "♪平賀椿季　ひらがつばき　cv. 九財翼" to "平賀椿季",
                "相澤 幌 　あいざわ ほろ" to "相澤 幌",
                "◯甘宮悠真　あまみやゆうま　CV三橋渡" to "甘宮悠真",
                // A two letter surname is not yet a full name, so るう stays.
                "犬谷 るう (CV: 陸 智希)" to "犬谷 るう",
            )) {
            val work =
                original.copy(sections = listOf(DoujinSection(DoujinSectionKind.CAST, "", line)))
            assertEquals(line, listOf(expected), work.albumCharacterNames)
        }
        val field =
            original.copy(
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.OTHER,
                            "",
                            "名前:猫柳花見　ねこやなぎ はなみ\n年齢:あなたの6歳年上\n職業:画家",
                        )
                    )
            )
        assertEquals(listOf("猫柳花見"), field.albumCharacterNames)
        val twice =
            original.copy(
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.CAST,
                            "キャラクター",
                            "名前:蒼井　誠也（あおい　せいや）\n年齢:18歳",
                        ),
                        DoujinSection(DoujinSectionKind.OTHER, "", "■キャラクター\n蒼井誠也\n年齢:18歳"),
                    )
            )
        assertEquals(listOf("蒼井 誠也"), twice.albumCharacterNames)
    }

    @Test
    fun connectsExplicitSequelAndOriginalEditionReferencesButDoesNotInventMissingMembership() {
        val result = albumWorkRelations(original, listOf(original, revisit, love, fifth, sixth))
        assertEquals(setOf("RJ325847", "RJ340365", "RJ426195"), result.seriesIds)
        assertEquals(setOf("RJ01059221", "RJ01199229"), result.otherCharacterIds)
    }

    @Test
    fun relationIsBidirectionalAndTransitive() {
        val library = listOf(original, revisit, love)
        for (work in library) {
            assertEquals(
                setOf("RJ325847", "RJ340365", "RJ426195"),
                albumWorkRelations(work, library).seriesIds,
            )
        }
    }

    @Test
    fun duplicateFoldersDoNotAddAnotherWork() {
        assertEquals(
            2,
            albumWorkRelations(original, listOf(original, original.copy(), revisit)).seriesIds.size,
        )
    }

    @Test
    fun characterMatchDoesNotProveSeriesMembership() {
        val result = albumWorkRelations(original, listOf(original, fifth))
        assertTrue(result.seriesIds.isEmpty())
        assertEquals(setOf("RJ01059221"), result.otherCharacterIds)
    }

    @Test
    fun circleOrVoiceActorAloneDoesNotProveRelationship() {
        val other = work("RJ888888", "", "・名字：别的人物").copy(cv = listOf("一条ひらめ"))
        val result = albumWorkRelations(original.copy(cv = other.cv), listOf(original, other))
        assertTrue(result.seriesIds.isEmpty())
        assertTrue(result.otherCharacterIds.isEmpty())
    }

    @Test
    fun matchingCharacterAtDifferentCircleIsNotLinked() {
        val other =
            fifth.copy(origCircle = "Other", origCircleNormkey = "other", origCircleId = "RG00001")
        assertTrue(
            albumWorkRelations(original, listOf(original, other)).otherCharacterIds.isEmpty()
        )
    }

    @Test
    fun officialSeriesNameEnablesOtherCharactersWithoutTitlePrefixGuessing() {
        val first = original.copy(seriesName = "人狼の発情期")
        val second = work("RJ888888", "", "・名前：別人").copy(seriesName = "人狼の発情期")
        assertEquals(
            setOf(first.productId, second.productId),
            albumWorkRelations(first, listOf(first, second)).seriesIds,
        )
    }

    @Test
    fun exactSeriesDeclarationLinksWorksWithoutUsingTitlePrefix() {
        val later = work("RJ999999", "这是《温泉旅店·紫月园》系列第六作。")
        assertEquals(
            setOf(fifth.productId, later.productId),
            albumWorkRelations(fifth, listOf(fifth, later)).seriesIds,
        )
    }

    @Test
    fun unrelatedPromotionalLinkDoesNotCreateSeries() {
        val other =
            work(
                "RJ888888",
                "这是前作的续篇。\n其他推荐作品\nhttps://www.dlsite.com/girls/work/=/product_id/RJ325847.html",
                "・名字：别的人物",
            )
        assertTrue(albumWorkRelations(original, listOf(original, other)).seriesIds.isEmpty())
    }

    @Test
    fun sameLineRecommendationCannotBecomeSeriesEvidence() {
        val other = work("RJ888888", "推荐：《温泉旅店·紫月园》系列第五作 RJ325847", "・名字：别的人物")
        assertTrue(albumWorkRelations(original, listOf(original, other, fifth)).seriesIds.isEmpty())
    }

    @Test
    fun recommendationHeadingCannotBecomeSeriesEvidence() {
        val other =
            work("RJ888888", "", "・名字：别的人物")
                .copy(
                    sections =
                        listOf(
                            DoujinSection(
                                DoujinSectionKind.OTHER,
                                "推荐作品",
                                "这是前作的续篇。\nhttps://www.dlsite.com/girls/work/=/product_id/RJ325847.html",
                            )
                        )
                )
        assertTrue(albumWorkRelations(original, listOf(original, other)).seriesIds.isEmpty())
    }

    @Test
    fun genericProtagonistsAreNotUsedToLinkWorks() {
        val first = original.copy(castNames = listOf("女主角"))
        val other = fifth.copy(castNames = listOf("女主角"))
        assertTrue(albumWorkRelations(first, listOf(first, other)).otherCharacterIds.isEmpty())
    }

    @Test
    fun ornamentedSheetEntryKeepsItsName() {
        val sheet = work("RJ01550477", "", "⭐︎ 陰科 玖生 / Kuo Kageshina ⭐︎\n【年齢】22歳\n【身長】173cm")
        assertEquals(listOf("陰科 玖生"), sheet.albumCharacterNames)
    }

    @Test
    fun ruledFuriganaIsDroppedFromTheName() {
        val sheet = work("RJ01391399", "", "朝倉　燈　―あさくら　ともる―　(26歳)\n職業:アクセサリーデザイナー")
        assertEquals(listOf("朝倉 燈"), sheet.albumCharacterNames)
    }

    @Test
    fun bracketedEntryNameSurvivesGluedProse() {
        val sheet =
            work(
                "RJ306138",
                "",
                "【藤堂蓮(とうどうれん)】日本东北地区的大户人家藤堂家的下任当家。年少，英俊，感性。\n【女主角】曾经是某地方公司的大小姐。不知为何从原本无忧无虑的生活之中沦落到在风月场所谋生的女子。",
            )
        assertEquals(listOf("藤堂蓮"), sheet.albumCharacterNames)
    }

    @Test
    fun colonPrefixedEntryYieldsTheName() {
        val sheet =
            work(
                "RJ309169",
                "",
                "【痴○1:手越淳也(28歳)】　CV:長塚コト\n痴○の常習犯。ヒロインをずっと狙っていた。\n【痴○2:前田一成(30歳)】　CV:けんぞう\n手越がヒロインにしていた痴○行為を見ていた。",
            )
        assertEquals(listOf("手越淳也", "前田一成"), sheet.albumCharacterNames)
    }

    @Test
    fun titledBracketsAreNotNames() {
        val sheet = work("RJ01099957", "", "【Monochrome \"SEX\" NO'1】\nそこにあるのは吐息とキス。余計な言葉はいらない……")
        assertTrue(sheet.albumCharacterNames.isEmpty())
    }

    @Test
    fun noticeBracketsAreNotNames() {
        val sheet =
            work(
                "RJ01165526",
                "",
                "※本作与「被験体にぴったりのイケメン同級生 (RJ436388)」有重复内容。\n【简体中文版台词】\n【感谢大家一直以来的支持的纪念作品】",
            )
        assertTrue(sheet.albumCharacterNames.isEmpty())
    }

    @Test
    fun otherWorksAdvertisementYieldsWorkTitlesNotCharacters() {
        val promo =
            DoujinSection(
                DoujinSectionKind.CAST,
                "シリーズ作品もおススメ♪",
                "【密着ラブラブ×イキ我慢】おまんこ調教♪焦らしまくり彼氏 / CV.三橋渡\n" +
                    "▼作品ページはこちら▼\nhttps://www.dlsite.com/girls/work/=/product_id/RJ01118119.html\n" +
                    "【全編密着囁き特化】おまんこ調教♪関西弁イジワル彼氏\n" +
                    "▼作品ページはこちら▼\nhttps://www.dlsite.com/girls/work/=/product_id/RJ01297278.html",
            )
        val album = work("RJ01611843", "").copy(sections = listOf(promo))
        assertTrue(album.albumCharacterNames.isEmpty())
    }

    @Test
    fun creditBlockThatLinksItsOriginalWorkStillNamesTheCast() {
        val credits =
            DoujinSection(
                DoujinSectionKind.OTHER,
                "▼Special Thanks",
                "原作:Yatomomin（ https://twitter.com/Yatomomin )\n《出演》\n" +
                    "廉 CV.古河彻人( https://x.com/old_river64 )\n雪 CV.叶月ひかり ( https://twitter.com/hzk_chan72 )\n" +
                    "原作请从下方连结确认。\nhttps://www.dlsite.com/girls/work/=/product_id/RJ01000236.html",
            )
        val album = work("RJ01204747", "").copy(sections = listOf(credits))
        assertEquals(listOf("廉", "雪"), album.albumCharacterNames)
    }

    /**
     * One album of one circle, its cast as the PC ships it and the blocks the page actually
     * carries.
     */
    private fun castWork(
        id: String,
        cast: List<String>,
        cv: List<String>,
        vararg blocks: Pair<DoujinSectionKind, String>,
    ): DoujinMeta =
        requireNotNull(
                parseDoujinJson(
                    """{"product_id":"$id","orig_circle":"愛狂しぃ","orig_circle_id":"RG01024049"}"""
                )
            )
            .copy(
                castNames = cast,
                cv = cv,
                sections = blocks.map { (kind, text) -> DoujinSection(kind, "", text) },
            )

    private val renamedJunior =
        castWork(
            "RJ01370786",
            listOf("小宫 郁"),
            listOf("六条銀"),
            DoujinSectionKind.CAST to "■小宫 郁（Komiya Kaoru）23岁\n以应届毕业生身份入职第二年的年轻社员。",
        )
    private val renamedSenior =
        castWork(
            "RJ01497867",
            listOf("小宮 郁", "瀬戸内"),
            listOf("六条銀 / 初時チェリー"),
            DoujinSectionKind.CAST to
                "■小宮 郁(こみや かおる)　CV: 六条銀 さま\nあなたの匂いが大好きな、あざとかわいい後輩。\n" +
                    "■瀬戸内　 CV: 初時チェリーさま\n営業部のエース。",
        )

    @Test
    fun variantSpellingOfOneCharacterMergesThroughHerActor() {
        val library = listOf(renamedJunior, renamedSenior)
        assertEquals(
            setOf("RJ01497867"),
            albumWorkRelations(renamedJunior, library).otherCharacterIds,
        )
        assertEquals(
            setOf("RJ01370786"),
            albumWorkRelations(renamedSenior, library).otherCharacterIds,
        )
    }

    @Test
    fun actorCreditedWithAnEllipsisInTheStaffBlockMergesHerToo() {
        val third =
            castWork(
                "RJ01553045",
                listOf("濑户内 凛太郎"),
                listOf("初時チェリー", "六条銀"),
                DoujinSectionKind.CAST to "濑户内 凛太郎\n　　年龄:27岁　　　　身高:185cm",
                DoujinSectionKind.CREDIT to
                    "・声优\n濑户内 凛太郎…初時チェリー\nhttps://x.com/cherry_uitoki\n" + "小宫郁・前辈A…六条银",
            )
        assertEquals(
            setOf("RJ01370786", "RJ01553045"),
            albumWorkRelations(renamedSenior, listOf(renamedJunior, renamedSenior, third))
                .otherCharacterIds,
        )
    }

    @Test
    fun oneActorVoicingTwoCharactersDoesNotMergeThem() {
        val first =
            castWork(
                "RJ01370786",
                listOf("小宫 郁"),
                listOf("六条銀"),
                DoujinSectionKind.CAST to "■小宫 郁　CV: 六条銀",
            )
        val second =
            castWork(
                "RJ01497867",
                listOf("天城 奏汰"),
                listOf("六条銀"),
                DoujinSectionKind.CAST to "■天城 奏汰　CV: 六条銀",
            )
        assertTrue(albumWorkRelations(first, listOf(first, second)).otherCharacterIds.isEmpty())
    }

    @Test
    fun oneActorInTwoDeclaredSeriesDoesNotMergeThem() {
        val first = renamedJunior.copy(seriesName = "气味控系列")
        val second =
            castWork(
                    "RJ01497867",
                    listOf("小宮 郁"),
                    listOf("六条銀"),
                    DoujinSectionKind.CAST to "■小宮 郁　CV: 六条銀",
                )
                .copy(seriesName = "温泉旅行系列")
        assertTrue(albumWorkRelations(first, listOf(first, second)).otherCharacterIds.isEmpty())
    }

    @Test
    fun anActorOfNoneIsNotAnIdentity() {
        // 无 is what a page writes for the unvoiced 你 role; the same pair does merge on 六条銀 above.
        val first =
            castWork(
                "RJ01370786",
                listOf("小宫 郁"),
                listOf("无"),
                DoujinSectionKind.CAST to "■小宫 郁　CV：无",
            )
        val second =
            castWork(
                "RJ01497867",
                listOf("小宮 郁"),
                listOf("无"),
                DoujinSectionKind.CAST to "■小宮 郁　CV：无",
            )
        assertTrue(albumWorkRelations(first, listOf(first, second)).otherCharacterIds.isEmpty())
    }

    @Test
    fun aRenameThatSharesNoCharacterStaysApartUntilTheSeriesLinksIt() {
        // 蜉蝣lantern's ROKU becomes 小禄 in its own Chinese edition: same actor, nothing in the name.
        val first =
            castWork(
                "RJ01071960",
                listOf("ROKU"),
                listOf("一条ひらめ"),
                DoujinSectionKind.CAST to "●ROKU CV:一条ひらめ\n实际年龄19岁。",
            )
        val second =
            castWork(
                "RJ01344059",
                listOf("小禄"),
                listOf("一条ひらめ"),
                DoujinSectionKind.CAST to "●小禄 CV：一条ひらめ\n实际年龄20岁。",
            )
        assertTrue(albumWorkRelations(first, listOf(first, second)).otherCharacterIds.isEmpty())
        val series =
            listOf(first.copy(seriesName = "無知なホー×レスくん"), second.copy(seriesName = "無知なホー×レスくん"))
        assertEquals(
            setOf("RJ01071960", "RJ01344059"),
            albumWorkRelations(series[0], series).seriesIds,
        )
    }

    @Test
    fun anActorThePageNeverPairsWithANameLinksNothing() {
        val first =
            castWork(
                "RJ01370786",
                listOf("小宫 郁"),
                emptyList(),
                DoujinSectionKind.CREDIT to "CV: 六条銀",
            )
        val second =
            castWork(
                "RJ01497867",
                listOf("小宮 郁"),
                emptyList(),
                DoujinSectionKind.CAST to "■小宮 郁　CV: 六条銀",
            )
        assertTrue(albumWorkRelations(first, listOf(first, second)).otherCharacterIds.isEmpty())
    }

    @Test
    fun differentCharactersSharingSingleKanjiOrSurnameOnlyDoNotMerge() {
        // 1. 仅共享单字「月」（ぷQ + 三橋渡：观月 阳 vs 籠守 葉月）
        val mizuki =
            castWork(
                "RJ01780624",
                listOf("观月 阳"),
                listOf("三橋渡"),
                DoujinSectionKind.CAST to "■观月 阳　CV: 三橋渡",
            )
        val hazuki =
            castWork(
                "RJ01515512",
                listOf("籠守 葉月"),
                listOf("三橋渡"),
                DoujinSectionKind.CAST to "■籠守 葉月　CV: 三橋渡",
            )
        assertTrue(
            albumWorkRelations(mizuki, listOf(mizuki, hazuki)).otherCharacterIds.isEmpty()
        )

        // 2. 仅共享单字「山」（達山尚哉 vs 若山知晃）
        val tatsuyama =
            castWork(
                "RJ01542979",
                listOf("達山尚哉"),
                listOf("二回戦中"),
                DoujinSectionKind.CAST to "■達山尚哉　CV: 二回戦中",
            )
        val wakayama =
            castWork(
                "RJ01169414",
                listOf("若山知晃"),
                listOf("二回戦中"),
                DoujinSectionKind.CAST to "■若山知晃　CV: 二回戦中",
            )
        assertTrue(
            albumWorkRelations(tatsuyama, listOf(tatsuyama, wakayama)).otherCharacterIds.isEmpty()
        )

        // 3. 仅同姓不同名（藤村瑠衣 vs 藤村彩人）
        val rui =
            castWork(
                "RJ01182943",
                listOf("藤村瑠衣"),
                listOf("三橋渡"),
                DoujinSectionKind.CAST to "■藤村瑠衣　CV: 三橋渡",
            )
        val ayato =
            castWork(
                "RJ01386005",
                listOf("藤村彩人"),
                listOf("三橋渡"),
                DoujinSectionKind.CAST to "■藤村彩人　CV: 三橋渡",
            )
        assertTrue(albumWorkRelations(rui, listOf(rui, ayato)).otherCharacterIds.isEmpty())
    }

    @Test
    fun hardenedCharacterAndRelationBoundaries() {
        // 1. 泛称人物（女主人公/先輩/彼氏）即使来自 supplied cast_names 也不连成同人物
        val roleA = work("RJ100010", "").copy(castNames = listOf("女主人公", "先輩"))
        val roleB = work("RJ100011", "").copy(castNames = listOf("女主人公", "先輩"))
        assertTrue(albumWorkRelations(roleA, listOf(roleA, roleB)).otherCharacterIds.isEmpty())

        // 2. 同社团不同 CV 或不同官方系列的同名角色不误连
        val diffCvA =
            castWork("RJ100012", listOf("瑞希"), listOf("三橋渡"), DoujinSectionKind.CAST to "■瑞希 CV: 三橋渡")
        val diffCvB =
            castWork("RJ100013", listOf("瑞希"), listOf("六条銀"), DoujinSectionKind.CAST to "■瑞希 CV: 六条銀")
        assertTrue(albumWorkRelations(diffCvA, listOf(diffCvA, diffCvB)).otherCharacterIds.isEmpty())

        val diffSeriesA =
            castWork("RJ100014", listOf("瑞希"), listOf("三橋渡"), DoujinSectionKind.CAST to "■瑞希 CV: 三橋渡")
                .copy(seriesId = "SRI_A", seriesName = "系列A")
        val diffSeriesB =
            castWork("RJ100015", listOf("瑞希"), listOf("三橋渡"), DoujinSectionKind.CAST to "■瑞希 CV: 三橋渡")
                .copy(seriesId = "SRI_B", seriesName = "系列B")
        assertTrue(
            albumWorkRelations(diffSeriesA, listOf(diffSeriesA, diffSeriesB)).otherCharacterIds.isEmpty()
        )

        // 3. 2字姓氏简称不误连（佐藤 vs 佐藤健太），但简化字 CV（六条銀 vs 六条银）仍能正常合并
        val satoA =
            castWork("RJ100016", listOf("佐藤"), listOf("六条銀"), DoujinSectionKind.CAST to "■佐藤 CV: 六条銀")
        val satoB =
            castWork("RJ100017", listOf("佐藤健太"), listOf("六条银"), DoujinSectionKind.CAST to "■佐藤健太 CV: 六条银")
        assertTrue(albumWorkRelations(satoA, listOf(satoA, satoB)).otherCharacterIds.isEmpty())

        val variantCvA =
            castWork("RJ100018", listOf("小宫 郁"), listOf("六条銀"), DoujinSectionKind.CAST to "■小宫 郁 CV: 六条銀")
        val variantCvB =
            castWork("RJ100019", listOf("小宮 郁"), listOf("六条银"), DoujinSectionKind.CAST to "■小宮 郁 CV: 六条银")
        assertEquals(
            setOf("RJ100019"),
            albumWorkRelations(variantCvA, listOf(variantCvA, variantCvB)).otherCharacterIds,
        )

        // 4. seriesOverride 与跨社团同 seriesId 在 albumWorkRelations 中生效
        val ovA = work("RJ100020", "").copy(seriesOverride = "手改系列")
        val ovB = work("RJ100021", "").copy(seriesOverride = "手改系列")
        assertEquals(setOf("RJ100020", "RJ100021"), albumWorkRelations(ovA, listOf(ovA, ovB)).seriesIds)

        val sidA = work("RJ100022", "").copy(origCircle = "Circle1", origCircleNormkey = "circle1", seriesId = "SRI_X")
        val sidB = work("RJ100023", "").copy(origCircle = "Circle2", origCircleNormkey = "circle2", seriesId = "SRI_X")
        assertEquals(setOf("RJ100022", "RJ100023"), albumWorkRelations(sidA, listOf(sidA, sidB)).seriesIds)

        // 5. 「大家一起来翻译」不作为共享社团触发人物关联
        val transA =
            work("RJ100024", "").copy(
                sellerCircle = "大家一起来翻译",
                origCircle = "",
                origCircleNormkey = "",
                castNames = listOf("小宫 郁"),
            )
        val transB =
            work("RJ100025", "").copy(
                sellerCircle = "大家一起来翻译",
                origCircle = "",
                origCircleNormkey = "",
                castNames = listOf("小宫 郁"),
            )
        assertTrue(albumWorkRelations(transA, listOf(transA, transB)).otherCharacterIds.isEmpty())
    }

    @Test
    fun stageNameAndRealNameInDescriptionAreRecognizedAsSameCharacter() {
        val kaito =
            work("RJ01200190", "", profile = "")
                .copy(
                    origCircle = "pRessest Love",
                    origCircleNormkey = "pressestlove",
                    cv = listOf("八神仙"),
                    characters =
                        listOf(
                            DoujinCharacter(
                                name = "KAITO",
                                description = "本名本郷快斗，是你（妹妹）的继兄。隶属于人气组合「LovePsychelicBoy」的主C。",
                            )
                        ),
                    sections = emptyList(),
                )
        val sequelRealNameOnly =
            work("RJ01658496", "", profile = "")
                .copy(
                    origCircle = "pRessest Love",
                    origCircleNormkey = "pressestlove",
                    cv = listOf("八神仙"),
                    characters =
                        listOf(
                            DoujinCharacter(
                                name = "本郷 快斗",
                                description = "義理の兄。有名大の薬学部を停学中。",
                            )
                        ),
                    sections = emptyList(),
                )
        val sequelSimplifiedRealName =
            sequelRealNameOnly.copy(
                productId = "RJ01658497",
                characters = listOf(DoujinCharacter("本乡快斗", "你的继兄。")),
            )

        assertEquals(listOf("本郷快斗"), extractCharacterAliases(kaito.characters.single()))
        assertEquals(listOf("KAITO（本郷快斗）"), kaito.albumCharacterDisplayNames)
        assertEquals(listOf("KAITO", "本郷快斗"), kaito.albumCharacterAllNames)

        // 即使不在同一官方系列，也应通过本名/艺名识别为同一人物
        assertEquals(
            setOf("RJ01658496"),
            albumWorkRelations(kaito, listOf(kaito, sequelRealNameOnly)).otherCharacterIds,
        )
        assertEquals(
            setOf("RJ01200190"),
            albumWorkRelations(sequelRealNameOnly, listOf(kaito, sequelRealNameOnly))
                .otherCharacterIds,
        )
        // 同 CV 下的简繁异体本名（本郷快斗 ↔ 本乡快斗）也能准确归并
        assertEquals(
            setOf("RJ01658497"),
            albumWorkRelations(kaito, listOf(kaito, sequelSimplifiedRealName)).otherCharacterIds,
        )
        // 跨作品去重计数把艺名与本名合并为 1 个人
        assertEquals(
            1,
            countDistinctCharacters(
                kaito.albumCharacterProfiles +
                    sequelRealNameOnly.albumCharacterProfiles +
                    sequelSimplifiedRealName.albumCharacterProfiles
            ),
        )
    }

    @Test
    fun aliasExtractionHandlesDiverseRealWorldPatternsAndSkipsFalsePositives() {
        assertEquals(
            listOf("KAITO"),
            extractCharacterAliases(
                DoujinCharacter(
                    "本郷 快斗",
                    "現役メンズ地下アイドル、人気グループ「LovePsychelicBoy」のセンター「KAITO」。",
                )
            ),
        )
        assertEquals(
            listOf("ON"),
            extractCharacterAliases(
                DoujinCharacter("業平橋 恩", "人气グループ「LovePsychelicBoy」の「ON」。")
            ),
        )
        assertEquals(
            listOf("如月 悠里"),
            extractCharacterAliases(DoujinCharacter("ユーリ(如月 悠里|きさらぎ ゆうり)", "成员。")),
        )
        assertEquals(
            listOf("千隼"),
            extractCharacterAliases(DoujinCharacter("chihaya", "本名千隼，26岁，身高175cm。")),
        )
        assertEquals(
            listOf("月岡桐真"),
            extractCharacterAliases(DoujinCharacter("霧夜", "27岁，职业是税理士。本名月岡桐真。独占欲强。")),
        )
        assertEquals(
            listOf("英 夏树"),
            extractCharacterAliases(DoujinCharacter("夏树", "本名是英 夏树。是嚣张又傲娇的本大爷系男子。")),
        )
        assertEquals(
            listOf("斉木美鶴"),
            extractCharacterAliases(DoujinCharacter("桜小路みつる", "29岁，新锐色情漫画家，本名斉木美鶴。")),
        )
        assertEquals(
            listOf("らむだ"),
            extractCharacterAliases(DoujinCharacter("ラムダ", "煽动堕落的恶魔实况主播。本名不明（配信名：らむだ），26岁。")),
        )
        // 全库扫描补充：爱称、昵称、用户名、带敬称爱称、结构化 aliases
        assertEquals(
            listOf("りゅりゅ"),
            extractCharacterAliases(DoujinCharacter("水嶋琉斗", "身高179cm，爱称“りゅりゅ”。")),
        )
        assertEquals(
            listOf("みーくん"),
            extractCharacterAliases(DoujinCharacter("永和仁 巳晴", "爱称‘みーくん’。")),
        )
        assertEquals(
            listOf("みょうぜん"),
            extractCharacterAliases(DoujinCharacter("明善", "打工店的昵称是「みょうぜん」。")),
        )
        assertEquals(
            listOf("お白湯"),
            extractCharacterAliases(DoujinCharacter("小佐田 遊", "在线上游戏中相识，用户名为「お白湯」。")),
        )
        assertEquals(
            listOf("ムネ様"),
            extractCharacterAliases(DoujinCharacter("天童 政宗", "日本顶级的偶像，被称为“ムネ様”。")),
        )
        assertEquals(
            listOf("凛酱"),
            extractCharacterAliases(DoujinCharacter("濑户内 凛太郎", "被上司(课长)称作「凛酱」。")),
        )
        assertEquals(
            listOf("本郷快斗"),
            extractCharacterAliases(DoujinCharacter("KAITO", "", aliases = listOf("本郷快斗"))),
        )
        // 纯读音括号不误当别名，且主名被清理干净；同作品拆分别名条目自动合并；漏网听者过滤
        val scrubbed =
            work("RJ01132134", "", profile = "")
                .copy(
                    characters =
                        listOf(
                            DoujinCharacter("時透 縁", "主人格。"),
                            DoujinCharacter("えにし", "时透縁的别名，你在剧情中称呼他为「縁」。"),
                            DoujinCharacter("菅田 隼也人(すがた はやと)", "高大帅气。"),
                            DoujinCharacter("陛(Kizahashi) 创玖(Kizuku)", "人气模特。"),
                            DoujinCharacter("ベーベちゃん(リスナー)", "听者。"),
                            DoujinCharacter("本故事的女主角", "听者。"),
                        ),
                    sections = emptyList(),
                )
        assertEquals(
            listOf("時透 縁（えにし）", "菅田 隼也人", "陛 创玖"),
            scrubbed.albumCharacterDisplayNames,
        )
        // 反面边界：本名不明 / 本名有 / 透露了本名 / 团体通称 / 剧情称号 均不得误提取
        assertTrue(
            extractCharacterAliases(DoujinCharacter("六", "本名有，但只有你知道。")).isEmpty()
        )
        assertTrue(
            extractCharacterAliases(DoujinCharacter("センセイ", "本名不明，充满谜团的男子。")).isEmpty()
        )
        assertTrue(
            extractCharacterAliases(DoujinCharacter("蒲田 丙午", "对‘你’产生好感后很快透露了本名。")).isEmpty()
        )
        assertTrue(
            extractCharacterAliases(
                    DoujinCharacter("胡桃りゅう", "偶像，隶属于偶像团体「XMANIACS」（通称：エクマニ），身高178cm。")
                )
                .isEmpty()
        )
        assertTrue(
            extractCharacterAliases(DoujinCharacter("盐次理土", "独自解决棘手案件，被称为天才刑警。")).isEmpty()
        )
    }
}
