# Villages: Rebuilt changelog

## Unreleased
- Fixed wild animals piling up in the world's villages with Respawning Animals: each one that wandered in was kept from despawning. A village keeps 16 at most now, and lets the rest go (they despawn once nobody's near).
- A service made free (for the village's hero) shows its emerald with a 0, instead of no price or what looked like 1 emerald.
- Fixed the server freezing (for half a minute or more at a time) while a cartographer charted the land for maps: the search no longer waits on new land being made.
- Raiders the guards take prisoner leave their raid, so the next wave no longer waits for them to die.
- **Raids on villages:** each wave comes from outside the palisade, on the surface and within 16 blocks of the bell's height (not in a cave or on a cliff top) and chat says which way it's coming from. Raiders with nobody to fight walk on toward the bell, through the gateways. A wave still about after a minute glows red, so the last of it can be found. The bell rings when the first wave comes: villagers go indoors and the doors are barricaded until the raid is over, day or night.
- **Raids on closed villages:** they come more often (every 2 to 4 other omens; closedRaidMinGap and closedRaidMaxGap). With no gateways to come in by, the raiders break a gap in the wall. It's walled up again the next morning; if you were made Hero of the Village, it's mended as a gateway instead, and the guards welcome you there for good (the village stays closed to everyone else).
- Hero of the Village only lowers prices in the village you saved (vanilla lowers them with every villager anywhere).
- On a day of a raid there's no toll, closed villages don't turn you back, and striking an animal in the fighting isn't animal abuse (killing one still is).
- **Omens:** every two to four days, and sometimes on a holiday, something unusual comes over a village. Nobody can see what's coming. A village's first three days are quiet, and a founded village gets none until its palisade stands (a week at least). Like the Calendar, they follow the world's days: a village nobody is near misses its omen.
  - First, the rains: silver sparks, falling petals, golden glints, grey or white ash, glyphs rising from the ground, or violet drops, for three to five minutes over the village. Nothing in chat: the villagers remark on it when you talk to them (and with Village Voices they know of it too). The rain falls around your camera, so a camera view over the village sees it as well.
  - Stand out under the sparks, petals or glints for ten seconds and you're blessed until the next dawn. **Silver Tongue:** fair arguments about a vote count for 9 instead of 6, and weak ones for 3. **Kindred:** regard you earn grows by half again. **Good Fortune:** traders' prices come down a sixth, and services cost 15% less. (Placeholder icons.)
  - Creative testing: the Ledger's testing page shows the next three omens and can bring any kind now. Brought there, a Raid button starts one at once.
  - **Raids:** between raids on a village fall 6 to 12 other omens (omenRaidMinGap and omenRaidMaxGap in the settings; a max of 0 turns them off), and then comes a purple haze over the village, thickening as it goes on. The villagers know what it means: raiders come as it fades, or later that day once you're in the village. If you're away all day, it passes. A Hamlet gets a level I raid, a Village level II and a Town level III. A village's first raid is one wave, its second two, and so on up to the difficulty's most (Easy 3, Normal 5, Hard 7); after that, between the middle and the most. No raids on peaceful, in a village of fewer than six, or within three days of a horde night.
  - Drinking an Ominous Bottle no longer starts a raid in a village. Walk in with Bad Omen and it settles over the village instead: its next omen is the haze, and the raid that follows is as strong as the bottle. A raid already under way still grows, as before.
  - **Hero of the Village:** see off a raid and the village gives you +5 standing, its services free while the effect lasts, a lasting "Hero of [Village]" line on its Ledger (with how many raids), and a victory feast at the bell the next day, with fireworks, confetti and a treat for each guest. A funeral the next day comes first, and then there's no feast.
- The Elder buys Ominous Bottles (Sell, with the bottle in hand) for 4 to 12 emeralds by strength, and they're gone for good.
- **Closed villages:** a few villages (about 1 in 20, never near world spawn, and never founded ones) are closed to outsiders. Before you get near, one walls itself in with a palisade that has no gateways (streets walled across too), builds its jail and keeps its watch posts every night.
  - Step inside and a guard tells you to turn back, then shoves you toward the way out for about a minute. Stay longer and it's a fine for trespassing, and the guards mean to take you in. Beaten down, you land in their jail, and once you're let out you're walked out of the village.
  - Nothing stops you getting in but the guards: no teleporting back. A village with no free cell fights on.
- Fixed the Village Light Builder from a Plans notice turning into a plain Auxiliary Marker when held, and then saying its design was gone from your library. One already affected mends itself the next time you aim it.
- **Jail talk box:** when a guard comes to read out your fines, the talk box opens by itself a moment later with Pay, Serve Time and Refuse. @jail still works.

## 1.1.2

### Highlights
- **Villager services:** a new Services reply. Smiths repair your gear, the cleric blesses you with golden hearts, the butcher feeds you, the librarian renames things (and with Village Voices finds you books), and the cartographer sells maps to nearby structures.
- **Swaying a vote:** a Vote reply shows how each villager means to vote. Your vote at the bell, good arguments (with Village Voices) and fine gifts can bring them round.
- **Outsider law:** some villages ask a toll of outsiders, and the Neighbours page shows how each nearby village takes to them.
- **Village lights:** builders put up lamp posts in a village's dark corners, and a More Lights vote adds more.
- **Plans notices and the Elder's Wares:** take on work for the village itself with its tools, bought from the Elder in the talk box.
- **Road surveys:** with RoadWeaver, carry a Surveyor's Stake to a neighbouring village to have a road built.
- **Calmer horde nights:** the bell rings three times, villagers stop running from house to house, and they shut their own doors.
- **Supplies overflow:** a full village sells its spare goods to the wandering trader on Market Day.

### Changes
- **Villager services:** many villagers now do things for you for a few emeralds, under a new **Services** reply. Prices follow how much work it is, a little cheaper the more they like you; the village's tax share goes to the Treasury, and using a service warms them to you (once a day).
  - **Armourer:** repairs your Helm, Chest, Legs, Boots, or Everything at once. **Weaponsmith:** the weapon in hand (vanilla weapons only). **Toolsmith:** pickaxes, shovels, hoes, shears, flint and steel. **Fisherman:** fishing rods. **Leatherworker:** leather armour, and elytra at master rank.
  - Enchanted gear needs a journeyman or better; netherite needs a master.
  - **Cleric:** a blessing of golden hearts, 1 at novice up to 3 at master, once a day. **Butcher:** a hearty meal that fills you up.
  - **Librarian:** renames what's in your hand (no anvil, no levels), and with Village Voices finds you a book on any subject you ask for ("Let me see if I have that book..." while they look). Text that doesn't fit a page carries onto the next.
  - **Cartographer:** each day charts the structures within 512 blocks and sells maps to the nearest two or three.
  - More Villagers' Miner, Forester, Hunter and Explorer offer services too. Which trades offer what is in `config/villages_rebuilt/services.json`, so other mods' professions can be added.
  - No services while you owe a fine or a repair bill, on a horde night, or mid-fight.
- New buildings going up have scaffolding at their four corners until they're finished. It can't be broken.
- With Supplementaries, villagers pop confetti poppers during the Founders' Day fireworks.
- **Swaying a vote:** on a vote day, every villager who may vote has a **Vote** reply listing the day's matters. Pick one to hear how they mean to vote ("I may vote against it.", "I'm undecided."), with a red-to-green bar showing where they lean. With Village Voices you can **Argue** your case in words: a good point moves them, a weak one doesn't, a rude one sets them against you. One argument per villager per matter each day.
- At the bell, your vote sways the villagers who vote after you, by how well they regard you and your standing (up to 20%; a villager who dislikes you is pushed the other way). A fine gift that day (emeralds, gold, diamonds, cake, golden apples and the like) makes them 10% more open to your side. All of one player's sway on a villager is capped at 30%.
- Whoever proposes a vote now always votes for it: a villager proposer is called to the bell from wherever they are, and a player proposer's aye is cast for them.
- **Village lights:** once its palisade is finished (or from its second day, with none), a village's builders put up 5-10 lights on posts in its darkest open corners, off its paths, doors and fields and at least 12 blocks apart, so monsters don't spawn inside. Each is a post of the village's own most common fence or wall with its most common torch or lantern on top (a torch if it has none). These first ones are free.
- A new vote, **More Lights** (Votes > Construct a Building), adds 2-5 more, paid from Supplies: a post (or a plank) and a torch or lantern (or a coal) each. Villagers call it themselves after two horde nights in four days, every few days at most.
- Setting: Village Lights (on by default).
- Helping with the Village Hammer earns standing: for a building, up to 3 by its size (1 per 100 blocks) times your share of it, shown when it's finished; for palisade columns and paths, 1 per 100 blocks, up to 3 a day. (Setting: Helping Standing, now the most it can earn.)
- Notices want standing: 20 to fill Restock notices or carry the village's mail, 30 to carry its chests and messages to other villages (settings: Notices At, Deliveries At). The Notices page says what each needs, and the Elder says so when you're not there yet.
- **Plans notices:** work on the village itself, from standing 20. Take one from the Elder (Affairs > Notices) and get the tool for it: a Palisade Framer (12-24 columns to mark or take down), a Pathway Spade (24-48 path blocks), a Deconstruction Marker (16-32 blocks), a Village Light Builder (3-5 lights, once the first lights are up), or a stake for the village's next building (and a Village Hammer to help raise it). A used-up tool, or the building finished, gives +1 standing. Two at once, of different kinds; a Plans tool works only for whoever took it, and the Ledger's Drop gives one up. (Setting: Plans Notices.)
- **The Elder's Wares:** the Elder sells the village's tools and its seal from the talk box (Affairs > Wares), no longer from the trade screen; replies you can't pick are greyed with the reason. Tools need standing 30 (setting: Tools At). Stakes and the charter are bought only through Commission and Found Village now, and masons no longer sell Pathway Spades.
- An Auxiliary Builder can be used by anyone with standing 30 in the village (jail cells still need the Planner, Marshal, an Advisor or the Elder).
- The Deconstruction Marker leaves palisade columns and the village's lights alone.
- Villages you founded post building Plans too, going by their own plan (a home, a farm or a workshop, whatever they'd build next).
- A guard killed by a zombie and turned into a zombie villager is no longer mourned as dead, and anyone cured before their funeral has it called off.
- Villagers called to the bell or a building who can't get off a ledge are helped down after 15 seconds, and found at the spot after 45.
- The Elder's Wares call the seal "Village Seal".
- Founders' Day fireworks: villagers under a roofed bell step out to open sky to watch.
- Villagers and golems found back at the bell are set down at the bell's own level, no longer on the roof over a roofed bell.
- **Road surveys (with RoadWeaver):** a village with no road to a neighbour posts a notice to survey one (standing 30, like deliveries). Take the Surveyor's Stake from the Elder, walk to the other village and set it by their bell, and RoadWeaver charts and builds the road. Pays by distance, with standing at both villages. Roads RoadWeaver already has are never asked for. (Setting: Road Surveys.)
- A standing guard turned into a zombie villager and cured goes back to being a guard, with the Armory's best weapon; the zombie's gear goes into the Armory.
- **Outsider law:** some villages ask a toll of outsiders (3-10 emeralds, good for the day). A guard asks on the way in, the talk box opening by itself: pay, or refuse and it's a fine (walking on a minute without paying is too). Residents and friends of the village (standing 50) go free. Most villages are open; which ones charge is settled by the world seed. The Elder can change it on the Laws page, and a villager elder brings in a toll after a horde night and lifts it once the village is doing well. (Settings: Outsider Law, No Toll At.)
- The Folk page is now a summary, with **Villagers** and **Neighbours** pages. Neighbours shows each nearby village, which way and how far, how it takes to outsiders, and whether a RoadWeaver road joins you.
- On a horde night, villagers at home check their own house's doors every 10-15 seconds and shut any left open, staying inside. One asleep gets up to shut it, then goes back to bed.
- Horde nights: the bell now rings out three times when the alarm is called, and villagers already indoors are no longer called out again every ten seconds (which had them running from house to house all night); only those still outside are.
- Repair bills can be paid from the talk box: guards and the Elder offer a **Bill** reply.
- **Supplies overflow:** when the Supplies run full, the village sells its spare goods to the wandering trader on Market Day (before it buys), down to 36 of 54 slots, and the trader pays well. Delivery chests are filled out with spare goods too, while the Supplies are over half full. Spare means odds and ends, one-offs and small stacks first; the village keeps its valuables (iron, gold, gems, potions, anything enchanted or named) and its few most plentiful blocks. Potions past 8 go to the Disposal.
- Creative testing: the standing buttons change standing (not villagers' regard), in steps of 5, with a separate Reset standing.

## 1.1.1

### Highlights
- **Standing is its own number:** each village keeps your standing, so a bad night that kills half its folk no longer drags it down. Work for the whole village counts in full, kindness to one villager for a quarter, and talk changes regard only.
- **Type to talk:** with Village Voices, a line to type on sits under the replies on every page of the talk box.
- **Votes in the talk box:** it opens by itself when an item is read out at the bell, with Yes, No, Stay Silent and a running count.
- **Rent a Bed:** arrive late with a delivery? The Elder lets a spare bed for the night for 2 emeralds.
- **Notices, tidied:** Important (mail, deliveries, messages) and Restock are counted apart, the Elder's notices sit under Affairs, and a village asks how your deliveries went.
- **Repairs and signs:** doors broken down in the night are put back each morning, and door signs now go up in ChoiceTheorem's Overhauled Villages.

### Changes
- With Village Voices, a line to type on sits under the replies on every page of the talk, in place of the "Talk" reply: start typing (or click it) to say something, and their answer comes in place of their line with the replies still below. What they'd just said (a greeting, a story, a fine settled) goes with it as theirs, so you can follow it up. Number keys still pick replies until you've typed something; Escape clears the line, and a second walks off.
- Gifting emeralds lets you pick how many first: step the count with the - and + buttons, the scroll wheel or the left and right arrows (Shift for ten at a time), starting at 1. A loan or payment owed to them is taken from it first.
- Jade shows "Belongs to <village>" on the village's animals: livestock it bought and their young, and the animals of a world-built village within its bounds.
- Where the Animal Abuse law stands, your first blow at one of the village's animals each day is held back: "That's Ashfell's cow. Striking the village's animals is against the law here." It does no harm and isn't an offense. An animal that went for you first (a snake that bites) gets no such pass.
- A villager bumped out of place while you talk with them (another villager shoving past) steps back to where they stood.
- With Village Voices, villagers know the real distance and way to their village's deliveries and warnings, so "how far is Birchworth?" gets the true answer.
- ". . ." now stays until every answer on its way has come (a reaction to a harvest gift, then your question), not just the first.
- The Notices page is split in two: **Important** (mail, deliveries and warnings) at the top, and **Restock** (wanted goods) below. Restock keeps up to 5; Important allows 1 under 10 villagers, 2 under 20, and 3 from 20 up. Restock no longer crowds mail and deliveries off the board.
- Votes in the talk box: when an item is read out at the bell, the box opens by itself beside the Elder (or the proposer) with Yes, No, Stay Silent and Leave, and a running count of ayes and nays. The outcome shows in the box for a moment before the next item. Leave (or Escape) keeps you silent for the rest of the day's vote; right-click the bell to come back. The box waits if you're in another screen, in a fight, gliding or riding ("right-click the bell to take part"). Your view turns to the speaker as it opens (setting: Turn to the Speaker). `@vote` still works.
- The Ledger's pages are in a new order: Folk, Notices, Planning; Threats, Allies, Politics; Expeditions, Storehouse, Calendar.
- The Elder's chests, letters and messages to carry are under Affairs > Notices, not on the main page.
- Warnings are now **Messages** on the Notices page and in the talk box. The letter's sign-off is on a page of its own, so a long message no longer cuts off the sending village's name.
- A Delivery Chest, letter or message in hand isn't offered as a gift.
- Important notices mix their kinds (a chest, a message, mail) rather than doubling up on one.
- Rent a Bed from the Elder (Affairs): a spare bed for the night, in an empty house if there is one, for 2 emeralds (setting: Bed for the Night). Sparks show over it until you're in it, and you're no trespasser there until morning. Not offered where you live.
- Weddings and funerals are never set for Trial Day, Founders' Day or Remembrance Day, so a gathering at the bell can't empty the jail's (or the other way round).
- Right-clicking a bell no longer uses the item in your hand as well; sneak + right-click still does.
- In the talk box, a reply lit by the mouse goes out when the mouse moves off the replies.
- With Action Text, no idle lines or footsteps over whoever the talk box is open with.
- Founders' Day: the Elder tells the founding story in three parts, a little apart, while you're at the bell.
- Sowing Day: planting in the village now says so (from the first crop, then every fourth), with the regard it earns; without farmers, the whole village thanks you.
- Door signs now go up in ChoiceTheorem's Overhauled Villages (their houses and workshops weren't recognised before), and the Planning page lists those villages' own buildings too.
- Doors broken down in the night (zombies) are found each morning and put back by the repair crew, in any of the village's own buildings except a house a player owns.
- A baby villager starts out feeling about you as its parents do, on average.
- Back from a Ledger view (following someone, a jail cell...), the Ledger opens a moment later, so Spatial GUI hangs it in front of you again rather than where the view's camera was looking.
- A village remembers the deliveries you finished for it (a chest, a message, its letters) for 3 days, so its folk can ask how it went.
- **Standing is its own number now**, kept by each village, instead of the average regard of whoever is near the bell. A night that kills half the village, or folk out in the fields, no longer moves it. It starts from the old average, then moves with what you do: anything for or against the whole village (notices, deliveries, defence, festivals, votes, fines paid) counts in full; a kindness to one villager (gifts, cures, requests, loans) counts for a quarter; talk only changes regard. Killing or striking villagers costs standing directly. Like regard, a bad name mends 3 a day and a good one fades 1 a day, never below the last 25 reached.
- While a Village Voices answer is on its way, ". . ." stays under their line, even when you turn to another page, until the answer takes the line's place.

## 1.1.0

### Highlights
- **Talk with villagers:** right-click a villager, guard, child or wandering trader to talk face to face. Gift, deliver, settle a fine, buy a house or commission one, all in the talk box.
- **Notices:** a new Ledger page of things the village needs: Wanted goods, Deliveries to neighbouring villages, Mail for its folk and Warnings for a neighbour's Elder.
- **Village work and the Armory:** villagers work their trades with what the village has (smiths smelt and forge, fletchers make arrows, clerics brew, fishermen fish). Guards equip themselves from a new Armory chest.
- **Named wandering traders:** four travellers with names, backstories and a signature item. Each visit they bring goods from one of thirteen trader sets, and on Market Day the village buys from them with its Treasury.
- **Horde nights:** when monsters flood in, the bell sounds, everyone goes indoors and the doors are barricaded until dawn.
- **Finding villages:** villages know their neighbours by name, distance and direction. An unvisited village's bell rings for you on the hour until you open its Ledger. Villages built without a bell get one.

### Talking with villagers
- Right-click a villager or guard (or sneak + right-click with an empty hand, or the Talk key) to talk face to face. Replies fade in beside them, clear of their head and arms. "Trade" opens their trades, and guards settle fines: pay, work it off or serve the time, with the guard saying the outcome.
- "Gift" gives what you're holding. "Deliver" hands in a request from anywhere in your inventory ("Request" shows what they need). "Return" gives back a lost item ("Lost" asks where it went). Replies show the item's icon, with its name on hover.
- The Elder's "Affairs":
  - Houses: buy an empty house or sell yours back.
  - Commission: order a house built, or get your stake again.
  - Found Village: a Village Charter, at Standing 50.
  - Threat: what the village needs dealt with.
  - News: today's doings and last night's losses.
  - Selling a raider's key, and History on Founders' Day.

  Payment comes straight from your emeralds. Replies you can't afford or haven't earned are greyed, with the reason on hover.
- Children: Talk, Play (Hide & Seek, or a Riddle with Village Voices) and Leave. Wandering traders: Talk, Trade, Travels and Leave.
- The talk box shows how the villager regards you, top right: green above zero, red below.
- Villagers react to "Leave", and to being walked away from, by how much they like you.
- With Village Voices: "Talk" opens a question box that grows as you type. The answer types out in the talk box (speed in settings) and stays in chat without popping up.
- Spatial GUI: the talk box stays put when the view moves. Screens are named for its screen list: VillagesRebuiltDialogue, VillagesRebuiltLedger, VillagesRebuiltChoice, VillagesRebuiltProfile and VillagesRebuiltSettings.
- Setting: Talk Box on Right (left by default).

### Notices and deliveries
- Notices: a new Ledger page with up to five things the village needs, posted each morning.
- Wanted: goods the village has run short of, such as the smiths' iron and coal, the fletcher's feathers, flint and string, leather, paper, wool where there's no shepherd, wheat, bread and logs.
  - Bring them to the Elder, the Advisor, a title-holder or whoever needs them, a few at a time if you like.
  - The village pays from its Treasury when it's all in, and everyone thinks a little better of you.
  - Each notice is up for 3 days.
- Deliveries: a Delivery Chest of goods for one of the village's named neighbours, collected from the Elder.
  - Hand it to the other village's Elder, Advisor or a title-holder within 2-5 days. Further takes longer, and pays more.
  - The manifest travels inside the chest. It gives the distance, direction and bearing in degrees (0 north, 90 east, as F3 reads) from the village that sent it.
- The Delivery Chest has its own crimson-and-gold screen, and looks like a small chest when held or dropped.
  - Right-click it in your inventory to open it, as with a bundle. Right-clicking it again, or the back arrow, returns you to your inventory.
  - What's inside can be taken. It's checked against the manifest on delivery: anything missing cuts the pay, and more than 30% missing pays nothing. Whoever checked it thinks less of you, and your own village thinks a good deal less of you and fines you when you're next there.
  - Now and then a manifest lists 10-20% less than was packed on one line, with the packed number crossed out.
  - A chest that's burned, blown up or left to rot fails the delivery at once. One whose days run out is gone.
- Mail: a Delivery Chest of 3-7 letters for folk in the village, from the Elder.
  - Hand each to the villager named on it ("Letter" in the talk) within 2 days, for 1 emerald a letter and a little of their regard.
  - Letters can be love letters, friendship letters, trading opportunities, letters from family in neighbouring villages, thank-you notes, invitations and overdue notices.
  - A love letter from an unpartnered villager makes the two likelier to pair up, more so with each one.
- Warnings: a sealed letter from the Elder to a neighbouring village's Elder, of trouble on the way: a rise in undead, an illager raid, wolves, bandits, blight or strange lights, vague on when. Deliver it within 2-4 days, for half what a supplies delivery pays.
- A delivery to a place with nobody there, or to a village with no bell and so no Elder, is called off when you get there, with half pay and no fault. That place isn't offered again until it has a bell.

### Village work and the Armory
- Village work: once a day in working hours, villagers work their trade with what the village has. Master makes twice what a Novice does. Setting: Village Work.
  - Fishermen keep two or three kinds of fish from what the fishing tables give where they live (modded fish included; nothing poisonous), and one more at Master.
  - Farmers grow one crop of their own (a second at Master; surplus wheat is baled), and shepherds shear white wool, all into the supplies, a stack of each at most.
  - Armorers, weaponsmiths and toolsmiths smelt the ore in the stores (any ore with a blast-furnace recipe).
  - Butchers cook raw meat and fish (any smoker recipe, or a furnace recipe from food to food, so modded meats work).
  - Armorers make iron armor for the Armory (diamond at Master, when there are diamonds), always the piece it has fewest of, up to 6 of each. Weaponsmiths make swords (up to 8), and leatherworkers leather armor (up to 4 of each piece).
  - Fletchers make 4 arrows a day of their own, or 8-16 with flint and feathers in the stores, up to 64 in the Armory.
  - Masons cut stone bricks from the Expeditions chest's stone (never the supplies' own), and fire bricks (no clay needed) with the rest of the day.
  - Clerics keep three potions of their own (one always Healing; a fourth at Master). They brew one to three a day of whichever the supplies are shortest of, up to 3 of each, without ingredients.
  - A villager's Ledger page shows what they made today, and what a farmer grows, a fisherman catches or a cleric brews.
- The Armory: a new storehouse chest (Ledger → Storehouse) of swords and armor for the guards.
  - A guard passing near a bell takes anything better than what they wear, and leaves the old piece in its place.
  - By day, gear worn past half is handed in, and the village's smiths mend it free the next morning: an armorer for armor, a weaponsmith for weapons, a toolsmith for either.
  - A world village's Armory starts with 3-7 iron swords and 2-3 sets of leather armor. A player-founded village's starts empty.
  - The night levy takes its swords from the Armory and hands them (and any armor) back at dawn. With no swords left, nobody can be levied that night.
  - The Armory Key: raiders can drop it alongside the others. A Marshal may open the Armory without one. The Storehouse page shows how many swords are left for the levy.
- Tidying up: villagers pick up things within 3.5 blocks (was 2.5) and put them where they belong. Weapons, armor, shields and arrows go in the Armory, food in the supplies (a stack of each at most), and the rest in Disposal. What a player drops is still left for 30 seconds first.
- Guards mend the village's iron golems by day: a golem below 70% health is patched with iron ingots from the supplies, until it's whole or the iron runs out.
- Expeditions bring back more, to keep the workshops going:
  - 8-14 finds a trip (was 5-10).
  - Mining parties find ore three times as often, bring it back by the handful (2-5 a find), and sift a little flint from the gravel.
  - Hunting parties bring back two animals' worth a find.
  - The Emerald Mines, trading and dungeon raids are unchanged.
- A village of 20 or more sends up to two expeditions of its own a day, when no player is its Voyager.

### Wandering traders and Market Day
- The world has four wandering traders, each named by a title or a calling rather than a surname (Old Marek, Saffi of the Oasis, Wenna of Willows, ...). Each has a backstory the AI starts from, and a signature item only they sell.
  - Whoever turns up is one of them, the same person every visit, so Village Voices remembers them from village to village. They keep what they think of you between visits.
  - One who dies is gone for good, and a new trader with a new name takes their place.
  - They're in data/villages_rebuilt/wandering_traders/, so a datapack or another mod can change them, add more or take some out.
- Trader sets: each visit, a trader brings 3-5 goods from one of thirteen sets. These replace vanilla's common stock (flowers, saplings, seeds, dyes and the like); the rare offer and their signature item stay.
  - The sets are Old Growth Lumberyard, Blast Quarry, Bright Kiln Pottery, Distant Dyeworks, Woven Weavery, Ancient Grain Bakery, Deepsea Fish Market, Lamplighter's Ship-Shop, Sage Scribe, Emberglass Works, The Apothecary's Assistant, Anvil's Armory and Ore Emporium.
  - A visit never brings the same set as either of the last two.
  - "Travels" in the talk has the trader tell where they've been.
  - The sets are in data/villages_rebuilt/trader_sets/. Patterns can cover whole families of items ("*:*_log" brings modded logs too), and a list of other-dimension items is left out of overworld sets. Datapacks and mods can add, change or remove sets.
- The Folk page lists the traders you've met under Travellers, with their visits, regard and when you last saw them ("last seen 3 hours ago").
- Market Day: the morning notice says when the trader comes ("a wandering trader arrives at 7am"), and their arrival names them and the stall their goods are from.
- Market Day buying: half an hour after a wandering trader reaches a village on Market Day, the village buys 2-3 of the goods from their stall.
  - It buys what it needs most first: gaps in the Armory, ore and ingots for its smiths, blocks for its builders, and food when the stores are low.
  - Each is bought as many times as the offer allows, without leaving the stall bare.
  - It pays from the Treasury without the tax, and spends no more than its share of what's there, less what notices have promised.
  - Weapons and armor go in the Armory, the rest in the Supplies.
  - Setting: Market Buying (25% of the Treasury; 0 turns it off).
- Wandering traders no longer sell the Village Hammer (the Elder still does).

### Villages and their people
- Villages are named before anyone visits. Each village knows its nearest neighbours by name (Village Details, with how far and which way), and a village you've heard of has that name when you get there. Setting: Neighbour Villages (3).
- A world village's families are worked out the first time it's seen.
  - A woman and a man sharing a house are a couple, and the village's children are theirs (two at most to a couple).
  - Someone living alone may be a couple's grown child.
  - Relatives are never paired, here or when villagers find partners later.
  - A villager's page shows their partner and children.
- The Ledger's Villagers page is now Folk, under headings:
  - Village: the Elder, the Advisor and title-holders first, in that order.
  - Guards: standing guards; the night levy stay with the village.
  - Families: each couple and their children.
  - Travellers.
- Bell calls: until you open a village's Ledger, its centre bell rings for you (only you hear it) on the hour from 8am to 6pm. It's two strokes, heard up to 96 blocks away, so a big village's centre can be found by ear. Setting: Bell Calls (0 turns it off).
- Villages the world built without a bell get one. These include CTOV's alpine mountain, mesa and fortified plains villages, and any others like them.
  - Once the village has loaded and its people are about, a bell goes up near the middle of its town centre, on a block of what the centre is mostly built of.
  - The spot is open and on the ground: never on a roof, and never on glass.
  - It happens once per village.
- Propose a Title: you can put yourself forward, if you're a resident in fair standing; the village votes on it.
- Horde nights: when enough monsters (12 by default) get inside the walls at night, the Marshal or Elder sounds the bell.
  - Everyone goes indoors, and the doors of their houses (within 12 blocks of a bed) are barricaded until dawn.
  - Zombies batter at barricaded doors but can't break them.
  - Settings: Horde Alarm, Horde Size.
- A full jail makes room for a caught zombie villager: the monster held longest is put to death early and the zombie villager takes its cell. A player or another zombie villager is never put to death this way.
- Houses for sale now include modded village houses (ChoiceTheorem's Overhauled Village and others), not just vanilla's.
- Village Voices knows what this mod's items are (the Elder sells the hammer, framer, marker, charter and stakes).

### Fixes
- A village is recognised anywhere on its ground, not only inside its buildings and roads: "Hand Over" shows for an Elder standing between houses.
- Neighbouring villages no longer include structures that only have "villager" in their name (statues, outcast camps) or ruins (remnants, overrun villages).
- Fighting off an animal that attacked you first (a snake, an angry wolf) is no longer animal abuse.
- A lapsed community service now says which village it was for.
- Community service: handing today's named goods to the named villager counts, even if the guard never assigned it.
- The Elder, the Advisor and title-holders never take up arms as guards. The Elder could pick up a fallen guard's sword.
- An Elder who becomes a guard (or is otherwise no longer a villager) gives up the place to the next eldest at once, instead of days later.
- A jobless Elder now opens a trade screen of their own for the village tools. Minecraft used to close it at once.
- Jail cells: spots on modded ground and grass, Terrain Slabs, hillsides (up to 4 blocks of slope) and under tree canopy now count.
- The Overview's "Today" line shows two votes at the same hour once ("2 votes at 3pm").
- Golem builders no longer get stuck being moved to a ledge and falling, over and over.

## 1.0.0
- First release.
