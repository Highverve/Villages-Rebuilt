package io.github.highverve.villagevoices;

import io.github.highverve.actiontext.ActionTextApi;
import java.util.Map;
import java.util.Random;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;

/** Villages: Rebuilt events (gifts, accidents, guiding...) turned into something the mob says. */
final class Reactions {
    private static final Random RNG = new Random();
    private static final String[] ACCIDENT = {"Hey! Watch the blade!", "Careful with that thing!", "Oof! Mind your swing!",
            "Watch where you swing that!", "Easy there, I'm on your side!", "Hey, aim for them, not me!"};
    private static final String[] STRUCK = {"Ow! What was that for?", "Hey! Stop that!", "Ouch! Are you mad?",
            "Don't you dare do that again!", "Why would you hit me?!"};
    private static final String[] STRUCK_GUARD = {"Strike me again and you'll regret it.", "That's your one warning.",
            "Try that again. I dare you.", "Hands off, or else."};
    private static final String[] NIGHT = {"Actually, it's late. I'm off to bed.", "Not tonight, I'm heading to bed.",
            "It's getting dark. I need my sleep.", "Sorry, it's bedtime for me.", "Maybe tomorrow. I'm going to bed."};
    private static final String[] BANISH = {"Off with you!", "You're not welcome here. Keep walking.",
            "Out! You know why.", "I said leave!", "Go on, get out of the village!", "Keep moving.",
            "Not one step further.", "You were told to stay away!", "Away with you!", "Don't make me tell you again."};
    private static final String[] ACCIDENT_GUARD = {"Watch it, I'm with you!", "Mind your swing, friend!",
            "Eyes on the enemy, not me!", "Careful! Same side, remember?"};

    /** What happened, told to the AI from the mob's side. %1$s = traveler, %2$s = detail. */
    private static final Map<String, String> EVENTS = Map.ofEntries(
            Map.entry("gift_eat", "(%1$s hands you %2$s, and you eat it right away. Thank them warmly and say how you feel about it, in your own words; never explain what it is, how it's made or what it's for.)"),
            Map.entry("gift_eat_favorite", "(%1$s hands you %2$s, your favorite food! You eat it happily. Thank them warmly and say how you feel about it, in your own words; never explain what it is, how it's made or what it's for.)"),
            Map.entry("gift_drink", "(%1$s hands you a %2$s, and you drink it. Thank them warmly and say how you feel about it, in your own words; never explain what it is, how it's made or what it's for.)"),
            Map.entry("gift_hold", "(%1$s gives you a %2$s to carry. You take it and hold on to it. Thank them warmly and say how you feel about it, in your own words; never explain what it is, how it's made or what it's for.)"),
            Map.entry("gift_wear", "(%1$s gives you %2$s to wear, and you put it on. Thank them warmly and say how you feel about it, in your own words; never explain what it is, how it's made or what it's for.)"),
            Map.entry("gift_keep", "(%1$s gives you %2$s. You keep it. Thank them warmly and say how you feel about it, in your own words; never explain what it is, how it's made or what it's for.)"),
            Map.entry("gift_tip", "(%1$s hands you %2$s, just as a gift. Thank them warmly and say how you feel about it, in your own words; never explain what it is, how it's made or what it's for.)"),
            Map.entry("gift_gross", "(%1$s tries to give you %2$s to eat. Gross! You refuse it.)"),
            Map.entry("gift_poison", "(%1$s tries to make you drink a %2$s, a harmful potion! You refuse.)"),
            Map.entry("gift_odd", "(%1$s tries to hand you a %2$s, which isn't something you drink. You refuse.)"),
            Map.entry("gift_child", "(%1$s tries to give you a %2$s, but you're just a child and it's not for you. You refuse.)"),
            Map.entry("gift_full", "(%1$s tries to give you %2$s, but your hands and pockets are full. You refuse.)"),
            Map.entry("paid", "(%1$s pays you the emeralds you asked for. Now you lead the way to the %2$s.)"),
            Map.entry("paid_part", "(%1$s hands you some emeralds: %2$s paid so far.)"),
            Map.entry("paid_failed", "(%1$s pays, but you can't go right now after all, so you give the emeralds back.)"),
            Map.entry("guide_arrived", "(You and %1$s have arrived at the %2$s you were guiding them to.)"),
            Map.entry("guide_arrived_night", "(You and %1$s have arrived at the %2$s, but it's dark now and you're far"
                    + " from home. You don't dare walk back alone, so you ask %1$s to keep you safe until morning.)"),
            Map.entry("guide_stuck_night", "(You can't find a way on to the %2$s, it's dark, and you're far from home."
                    + " You ask %1$s to keep you safe until morning.)"),
            Map.entry("escort_start", "(It's dark and you're far from home. You don't dare go back alone, so you ask"
                    + " %1$s to keep you safe until morning.)"),
            Map.entry("escort_done", "(Morning has come. You thank %1$s warmly for keeping you safe through the night and"
                    + " head home.)"),
            Map.entry("escort_abandoned", "(%1$s left you alone out here in the dark! You're hurt and frightened, and"
                    + " start for home on your own.)"),
            Map.entry("debt_paid", "(%1$s pays you the %2$s emeralds they owed you.)"),
            Map.entry("debt_part", "(%1$s pays you part of what they owe; %2$s emeralds are still owed.)"),
            Map.entry("debt_reminder", "(%1$s still hasn't paid the %2$s emeralds they owe you for guiding them."
                    + " Remind them.)"),
            Map.entry("debt_unpaid", "(%1$s never paid the %2$s emeralds they promised you. You feel cheated and tell"
                    + " them so.)"),
            Map.entry("guide_lost", "(You lost %1$s on the way to the %2$s, so you're heading back home.)"),
            Map.entry("follow_night", "(It's getting dark. You stop following %1$s and head home.)"),
            Map.entry("follow_far", "(You've come far from home and feel uneasy. You stop following %1$s and head back.)"),
            Map.entry("follow_lost", "(You lost sight of %1$s, so you head back home.)"),
            Map.entry("stay_night", "(It's getting dark, so you stop waiting and head home.)"),
            Map.entry("bought", "(%1$s hands you the %2$s you agreed on, and you pay them the %3$s emeralds as promised.)"),
            Map.entry("bought_short", "(%1$s hands you the %2$s. You'd agreed on %4$s emeralds, but it's only worth %3$s"
                    + " to you, or that's all you can spare, so you pay %3$s and explain why.)"),
            Map.entry("buy_broke", "(%1$s gives you the %2$s, but you have no emeralds left to spare today. Apologize;"
                    + " you'll keep it as a gift unless they want it back.)"),
            Map.entry("buy_worthless", "(%1$s gives you %2$s and wants emeralds for it, but it's of no real use to you."
                    + " You won't pay for it, but they can have it back.)"),
            Map.entry("theft_own", "(You just watched %1$s take %2$s out of YOUR chest, by your own bed, without asking!"
                    + " Confront them.)"),
            Map.entry("theft_seen", "(You just saw %1$s help themselves to %2$s from a chest that isn't theirs. Call them on it.)"),
            Map.entry("request_done", "(%1$s brings you the %2$s you needed! You're grateful and hand them the %3$s"
                    + " emeralds you promised.)"),
            Map.entry("request_part", "(%1$s brings you some of what you needed; you still need %2$s.)"),
            Map.entry("loan_repaid", "(%1$s pays back the %2$s emeralds they owed you from the loan. You're pleased.)"),
            Map.entry("loan_part", "(%1$s pays back part of the loan; %2$s emeralds are still owed.)"),
            Map.entry("loan_reminder", "(%1$s still owes you %2$s emeralds from the loan, and it's due. Remind them.)"),
            Map.entry("loan_default", "(%1$s never paid back the %2$s emeralds you lent them. You feel betrayed, and"
                    + " you'll tell the others.)"),
            Map.entry("intro_met", "(%2$s just brought %1$s over to meet you and spoke well of them. Greet %1$s.)"),
            Map.entry("intro_lost", "(You were taking %1$s to meet %2$s, but you couldn't find them. Say so; you're"
                    + " heading back.)"),
            Map.entry("sold", "(%1$s paid you, so you hand over the %2$s you sold them.)"),
            Map.entry("fine_demand", "(You're a guard. %1$s owes the village a fine of %2$s emeralds for their"
                    + " crimes. Stop them and demand it; they can pay you right here.)"),
            Map.entry("fine_part", "(%1$s pays part of their fine; %2$s emeralds are still owed.)"),
            Map.entry("fine_paid", "(%1$s has paid their fine in full. Acknowledge it; the matter is settled.)"),
            Map.entry("key_sold", "(You're the village elder. %1$s just handed you a %2$s they took from a raider, so it"
                    + " can't be used to rob the village; you paid them %3$s emeralds from the treasury for it. Thank them.)"),
            Map.entry("burglary_seen", "(You just saw %1$s use a stolen key at the village bell and help themselves to the"
                    + " %2$s! Cry out in alarm and say you're fetching the guards.)"),
            Map.entry("burglary_inspect", "(You're a guard. Someone's been at the %2$s by the village bell; you're going"
                    + " to look. Mutter about it, suspicious.)"),
            Map.entry("burglary_caught", "(You're a guard. You've caught %1$s robbing the village's %2$s with a stolen key."
                    + " Shout at them to stop and yield: everything they took goes back, and they'll pay the fine for"
                    + " burglary. %3$s)"),
            Map.entry("burglary_seized", "(You're a guard. %1$s yielded, and you've taken back the %2$s stolen items you"
                    + " found on them. %3$s emeralds were added to their fine for what's missing (if 0, nothing was missing)."
                    + " Tell them so, sternly, and that the fine is to be paid to you.)"),
            Map.entry("banished", "(You're a guard. %1$s is banished from the village. Tell them so, firmly: they must"
                    + " leave, and can only come back early by paying their %2$s emerald fine.)"),
            Map.entry("jailed", "(You're a guard. You just beat %1$s down and threw them in the village jail. Tell them,"
                    + " sternly, that they'll sit in the cell until their fines are read.)"),
            Map.entry("jail_fines", "(You're a guard, standing at the jail cell %1$s is locked in. Read out their fines:"
                    + " %2$s emeralds. If they pay, they walk free; if they refuse or can't, they're banished from the"
                    + " village. Ask them which it'll be.)"),
            Map.entry("jail_paid", "(You're a guard. %1$s paid their fines in jail, so you've let them out. Tell them to"
                    + " behave from now on.)"),
            Map.entry("jail_break", "(You're a guard. %1$s just broke out of the village jail! Shout at them to stop.)"),
            Map.entry("guard_hears", "(You're a guard. %2$s)"),
            Map.entry("guard_question", "(You're a guard. %2$s)"),
            Map.entry("yielded", "(You're a guard. %1$s attacked someone in the village and you went after them, but"
                    + " they've just yielded, shield up. Accept their surrender, sternly. Tell them the assault means fines:"
                    + " they owe %2$s emeralds, paid to you here and now (if that's 0, a warning will do this time). Any more"
                    + " trouble and you won't stop.)"),
            Map.entry("threat_warning", "(You're a guard. You just heard %1$s threaten to kill %2$s. That's against the"
                    + " law here: give them a stern warning, and tell them that if they lay a hand on anyone now, you'll treat"
                    + " it as an attack.)"),
            Map.entry("threat_fine", "(You're a guard. You just heard %1$s threaten someone with a sword in hand. Tell"
                    + " them that's a %2$s emerald fine, they can pay you here, and if they strike anyone now you'll take them"
                    + " down.)"),
            Map.entry("sign_vandal", "(You just saw %1$s scrawl on a sign in the village. Tell them off: that's"
                    + " vandalism, and there's a fine for it.)"),
            Map.entry("sign_defaced", "(You just saw %1$s deface one of the village's own signs, one that says who lives or"
                    + " works there. You're cross: tell them that's a hefty fine for vandalism.)"),
            Map.entry("litter_warning", "(You're a guard. You saw %1$s drop %2$s and leave it lying in the village."
                    + " Give them a stern warning about littering: next time it's a fine.)"),
            Map.entry("litter_fine", "(You're a guard. %1$s dropped %2$s in the village and left it again, after being"
                    + " warned. Tell them that's a one-emerald fine for littering; they can pay you right here.)"),
            Map.entry("new_neighbor", "(%1$s has just made their home here in the village, in a bed near you. Welcome"
                    + " them as a new neighbor.)"),
            Map.entry("night_watch_ask", "(You're a guard. It's night and monsters prowl. Ask %1$s to help keep watch"
                    + " and fight off any monsters near the village tonight.)"),
            Map.entry("night_watch_thanks", "(Last night %1$s helped defend the village, slaying %2$s monsters. Thank"
                    + " them warmly; the whole village is grateful.)"),
            Map.entry("event_attended", "(%1$s came to the %2$s at the village bell. Tell them you're glad they came.)"),
            Map.entry("house_bought", "(%1$s has paid in full and bought the %2$s from the village. Hand it over"
                    + " warmly: it's their home now.)"),
            Map.entry("house_sold", "(You've just bought %1$s's house back for the village and paid them %2$s"
                    + " emeralds. Say it's a fair price and the village will put it to good use.)"),
            Map.entry("house_reward", "(%1$s has earned the village's deep gratitude. As elder, you hand them a"
                    + " builder's stake for a %2$s house, a gift from the whole village: set it where they like, and the"
                    + " builders will raise it. Say so with pride.)"),
            Map.entry("charter_paid", "(%1$s has paid in full for a Village Charter. Hand it over and wish them well"
                    + " founding their new village, far from here; tell them to set it on open ground.)"),
            Map.entry("charter_part", "(%1$s paid part of the price of the charter; %2$s emeralds are still owed."
                    + " Say so.)"),
            Map.entry("commission_paid", "(%1$s has paid in full for a %2$s. Hand them the builder's stake and tell"
                    + " them to set it wherever they want the house, near the village; the villagers will build it.)"),
            Map.entry("commission_part", "(%1$s paid part of the price of their house; %2$s emeralds are still owed."
                    + " Say so.)"),
            Map.entry("house_done", "(The house the village built for %1$s is finished! Welcome them to their new"
                    + " home, proudly.)"),
            Map.entry("bill_paid", "(%1$s just paid their repair bill in full. Thank them; the matter's settled.)"),
            Map.entry("bill_part", "(%1$s paid part of their repair bill; %2$s emeralds are still owed. Say so.)"),
            Map.entry("seen_on_fire", "(%1$s is on fire right in front of you! Shout at them to find water, quickly.)"),
            Map.entry("seen_hurt", "(%1$s walks up looking badly hurt, bloodied and limping. You're worried; say so,"
                    + " briefly.)"),
            Map.entry("seen_armor", "(%1$s walks by in %2$s. You're impressed; remark on it, briefly.)"),
            Map.entry("welcome_back", "(%1$s is back in the village after %2$s days away! Welcome them back warmly,"
                    + " briefly.)"),
            Map.entry("house_visit", "(You've dropped by %1$s's home for a friendly visit. Say hello, and say something"
                    + " nice about their place.)"),
            Map.entry("villager_trade", "(You've just traded some of your %3$s for %4$s with your neighbor %2$s. Say one"
                    + " short, cheerful line about the deal, to %2$s, not to %1$s.)"),
            Map.entry("lost_item", "(You've lost your %2$s, %3$s. Ask %1$s if they've seen it; you'd reward them for"
                    + " bringing it back.)"),
            Map.entry("lost_returned", "(%1$s brings back your %2$s that you lost! You're overjoyed, and hand them %3$s"
                    + " emeralds as thanks.)"),
            Map.entry("lost_not_mine", "(%1$s tries to hand you %2$s, but it isn't yours. Going by the name, tell them"
                    + " whose it is and to take it to them.)"),
            Map.entry("trespass_warn", "(%1$s has come into your home uninvited. Startled and annoyed, tell them to"
                    + " get out right now.)"),
            Map.entry("trespass_guards", "(%1$s still won't leave your home. You've called the guards on them; say so.)"),
            Map.entry("trespass_angry", "(%1$s still won't leave your home, and there's no guard nearby. You're angry"
                    + " and a little frightened.)"),
            Map.entry("crop_warn", "(You just saw %1$s harvesting the village's crops without asking. Warn them: those"
                    + " fields feed the village, and next time it's a fine.)"),
            Map.entry("crop_fine", "(%1$s keeps taking the village's crops after being warned. Tell them the guards"
                    + " will hear about it: that's a fine.)"),
            Map.entry("crop_fine_guard", "(You're a guard. %1$s keeps harvesting the village's crops after a warning."
                    + " That's a one-emerald fine for stealing crops; they can pay you.)"),
            Map.entry("crop_trample", "(%1$s just trampled the village crops. Tell them to watch where they step.)"),
            Map.entry("arson_seen", "(You just saw %1$s %2$s in the village! Arson! You're horrified and furious; the"
                    + " guards will hear of this.)"),
            Map.entry("arson_guard", "(You're a guard. You just saw %1$s %2$s in the village: arson. That's a"
                    + " five-emerald fine; tell them so, sternly, and to put it out.)"),
            Map.entry("guard_fled", "(You're a guard. %1$s walked away in the middle of your questioning. That makes it"
                    + " a %2$s-emerald fine for fleeing a hearing; call it after them.)"),
            Map.entry("service_done", "(You're a guard. %1$s finished the community service you gave them (%2$s)."
                    + " Thank them, and say the matter is settled.)"),
            Map.entry("founders_story", "(It's Founders' Day and the village has gathered at the bell. You're the village"
                    + " elder, and you tell the founding story in three parts. This is the first: how %2$s, the arrival and"
                    + " the first days, in two or three vivid sentences, to %1$s and everyone. Don't finish the story yet.)"),
            Map.entry("founders_story_2", "(Founders' Day, at the bell. You go on with the founding story (%2$s), the second"
                    + " part: a hard time the founders came through (a bad winter, a flood, raiders, sickness), in two or three"
                    + " vivid sentences. Carry on from what you just told; don't finish yet.)"),
            Map.entry("founders_story_3", "(Founders' Day, at the bell. You end the founding story (%2$s): how the founders'"
                    + " work became the village everyone stands in today, in two or three warm, proud sentences. Then wish"
                    + " everyone a happy Founders' Day.)"),
            Map.entry("treat", "(It's Founders' Day. You hand %1$s %2$s as a festival treat. Say something cheerful.)"),
            Map.entry("harvest_gift", "(It's Harvest Day, and you're sharing the harvest: you hand %1$s %2$s.)"),
            Map.entry("sowing_thanks", "(It's Sowing Day, and %1$s has been helping plant the village fields. Thank them.)"),
            Map.entry("closed_remembrance", "(It's the afternoon of Remembrance Day and you've closed shop to remember the"
                    + " dead. %1$s wants to trade; gently tell them not today, come back tomorrow.)"),
            Map.entry("cured", "(You were sick with a fever, and %1$s just gave you %2$s. You already feel much better."
                    + " Thank them warmly.)"),
            Map.entry("intro_rival", "(%2$s just brought %1$s over to meet you, but you can't stand %2$s. Greet"
                    + " %1$s coolly; you're suspicious of anyone %2$s vouches for.)"),
            Map.entry("vandal_seen", "(You just saw %1$s break part of someone's home here in the village (a %2$s)."
                    + " Tell them off, briefly.)"),
            Map.entry("hs_found", "(You were hiding in a game of hide and seek, and %1$s just found you! React, giggling.)"),
            Map.entry("hs_lost", "(You were hiding in a game of hide and seek, and %1$s couldn't find you in time! You"
                    + " come back out laughing and tease them a little.)"),
            Map.entry("guard_warning", "(You're a guard. %2$s)"),
            Map.entry("guard_fine", "(You're a guard. %2$s)"),
            Map.entry("volunteer", "(You just picked up a %2$s and decided to become one of the village guards. Say so, proudly.)"),
            Map.entry("vote_request", "(You'd like the village to vote tomorrow afternoon on: %2$s. You've come to ask"
                    + " %1$s, the village's Elder, to allow the vote. Ask them, briefly and politely.)"),
            Map.entry("title_given", "(%1$s, the village's Elder, just made you the village's %2$s. You're honored; thank"
                    + " them.)"),
            Map.entry("title_taken", "(%1$s, the village's Elder, just took away your title of %2$s. You're hurt and say"
                    + " so, briefly.)"),
            Map.entry("baby", "(You and %2$s just had %3$s! You're overjoyed and tell %1$s. If the baby has a name,"
                    + " use it; don't make up another.)"));

    private static final Map<String, String> CANNED = Map.ofEntries(
            Map.entry("gift_eat", "Mm, thank you!"), Map.entry("gift_eat_favorite", "My favorite! Thank you!"),
            Map.entry("gift_drink", "Thank you!"), Map.entry("gift_hold", "For me? Thank you!"),
            Map.entry("gift_wear", "Oh, thank you!"), Map.entry("gift_keep", "Thank you, I'll keep it safe."),
            Map.entry("gift_tip", "Oh! Thank you!"), Map.entry("gift_gross", "Ugh, no thank you!"),
            Map.entry("gift_poison", "I'm not drinking that!"), Map.entry("gift_odd", "What am I to do with that?"),
            Map.entry("gift_child", "Mama says I can't have that!"), Map.entry("gift_full", "My hands are full!"),
            Map.entry("paid", "Right, follow me!"), Map.entry("paid_part", "A little more, please."),
            Map.entry("paid_failed", "Sorry, I can't go after all. Here."),
            Map.entry("guide_arrived", "Here we are!"), Map.entry("guide_lost", "Where did you go? I'm heading back."),
            Map.entry("guide_stuck", "I can't find a way through. I'm heading back."),
            Map.entry("follow_night", "It's getting dark, I'm going home."),
            Map.entry("follow_far", "This is far enough for me. I'm going back."),
            Map.entry("follow_lost", "Hello? I'll head home, then."), Map.entry("stay_night", "It's late, I'm going home."),
            Map.entry("volunteer", "I'll protect the village!"), Map.entry("baby", "We have a little one!"),
            Map.entry("title_given", "I'm honored. Thank you!"),
            Map.entry("vote_request", "Elder, may the village vote on something tomorrow?"), Map.entry("title_taken", "I... see."),
            Map.entry("guide_arrived_night", "Here we are... but it's dark. Stay with me till morning?"),
            Map.entry("guide_stuck_night", "I can't go on, and it's dark. Please stay with me till morning."),
            Map.entry("escort_start", "It's too dark to go back alone. Stay with me till morning?"),
            Map.entry("escort_done", "Morning! Thank you for watching over me."),
            Map.entry("escort_abandoned", "You left me out here alone!"),
            Map.entry("bought", "As promised. Here you are."), Map.entry("bought_short", "This is all I can give for it."),
            Map.entry("buy_broke", "I've nothing left to pay you with today, sorry."),
            Map.entry("buy_worthless", "I can't pay for that, sorry."),
            Map.entry("theft_own", "Hey! That's my chest!"), Map.entry("theft_seen", "Hey, that's not yours!"),
            Map.entry("request_done", "Just what I needed! Here, for your trouble."),
            Map.entry("request_part", "That helps, thank you. I still need a few more."),
            Map.entry("loan_repaid", "Paid in full. Thank you!"), Map.entry("loan_part", "That's a start."),
            Map.entry("loan_reminder", "About that loan... it's due."),
            Map.entry("loan_default", "You never paid me back. Everyone will hear of this."),
            Map.entry("intro_met", "Well met! Any friend of theirs is welcome here."),
            Map.entry("intro_lost", "I can't find them. Maybe another time."),
            Map.entry("sold", "Here you are, as agreed."),
            Map.entry("fine_demand", "You owe the village a fine. Pay up."),
            Map.entry("fine_part", "That's a start. The rest, please."), Map.entry("fine_paid", "Paid in full. We're square."),
            Map.entry("key_sold", "Better in my hands than a raider's. Thank you."),
            Map.entry("burglary_seen", "Thief! Guards! Guards!"),
            Map.entry("burglary_inspect", "Who's been at the stores?"),
            Map.entry("burglary_caught", "Stop, thief! Yield!"),
            Map.entry("burglary_seized", "I'll take all of that back. Now pay the fine."),
            Map.entry("banished", "You're banished. Leave the village, now."),
            Map.entry("jailed", "That's enough. You'll sit in a cell until your fines are read."),
            Map.entry("jail_fines", "Your fines come to a fair sum. Pay, and you walk. Refuse, and you're banished."),
            Map.entry("jail_paid", "Paid. Out you go, and behave yourself."),
            Map.entry("jail_break", "Jailbreak! Stop right there!"),
            Map.entry("guard_hears", "I'll have a word with them."),
            Map.entry("guard_question", "There's been a complaint about you. What happened?"),
            Map.entry("yielded", "That's it, stand down. You'll pay for that assault, and you'll pay me now."),
            Map.entry("threat_warning", "Watch your mouth. Lay a hand on anyone now and I'll treat it as an attack."),
            Map.entry("threat_fine", "Put that blade away. That's a fine, and one swing and you're done."),
            Map.entry("sign_vandal", "Hey! That's vandalism. You'll pay for that."),
            Map.entry("sign_defaced", "That sign was ours! That's a fine, and not a small one."),
            Map.entry("litter_warning", "Hey! Don't leave your junk lying around. Next time it's a fine."),
            Map.entry("litter_fine", "I warned you. That's a fine for littering."),
            Map.entry("new_neighbor", "Oh! You're our new neighbor? Welcome!"),
            Map.entry("night_watch_ask", "Long night ahead. Help us keep the monsters off?"),
            Map.entry("night_watch_thanks", "Thanks for standing watch last night."),
            Map.entry("event_attended", "I'm glad you came."),
            Map.entry("house_bought", "It's yours now. Welcome home!"),
            Map.entry("house_sold", "A fair price. The village will look after it."),
            Map.entry("house_reward", "The village wants you to have this. A house, on us. Set the stake wherever you like."),
            Map.entry("charter_paid", "Here's your charter. May your new village grow strong."),
            Map.entry("charter_part", "A good start. The rest when you have it."),
            Map.entry("commission_paid", "Paid in full! Here's your builder's stake. Set it where you want the house."),
            Map.entry("commission_part", "That's a start. The rest when you have it."),
            Map.entry("house_done", "Your house is finished! Welcome home, neighbor."),
            Map.entry("bill_paid", "That covers the repairs. Thank you."),
            Map.entry("bill_part", "That's a start on the repair bill."),
            Map.entry("seen_on_fire", "You're on fire! Water, find water!"),
            Map.entry("seen_hurt", "You look terrible. Are you alright?"),
            Map.entry("seen_armor", "Now that's some fine armor!"),
            Map.entry("welcome_back", "Well, look who's back! It's been a while."),
            Map.entry("house_visit", "Hello, neighbor! Just stopping by. Lovely place you have."),
            Map.entry("villager_trade", "Pleasure doing business, neighbor."),
            Map.entry("lost_item", "Have you seen my things? I lost something out past the village."),
            Map.entry("lost_returned", "You found it! Thank you so much. Here, take this."),
            Map.entry("lost_not_mine", "That's not mine. Check the name on it."),
            Map.entry("trespass_warn", "Hey! What are you doing in my house? Get out!"),
            Map.entry("trespass_guards", "That's it, I'm calling the guards! Guards!"),
            Map.entry("trespass_angry", "Get out of my house! Please, just go!"),
            Map.entry("crop_warn", "Hey! Those crops aren't yours. Leave them, or it's a fine next time."),
            Map.entry("crop_fine", "I told you to leave those crops! The guards will hear about this."),
            Map.entry("crop_fine_guard", "Stealing crops, after a warning. That's a fine."),
            Map.entry("crop_trample", "Watch your step! You're trampling the crops!"),
            Map.entry("arson_seen", "Fire! What are you doing?! The guards will hear about this!"),
            Map.entry("arson_guard", "Arson! That's a five-emerald fine. Put it out, now!"),
            Map.entry("guard_fled", "Walking away from a hearing? That's a fine. Two emeralds!"),
            Map.entry("service_done", "Good work. We'll call that settled."),
            Map.entry("founders_story", "Long ago, our founders came here with nothing but seeds and hope."),
            Map.entry("founders_story_2", "That first winter nearly finished them. They shared every crust and held on."),
            Map.entry("founders_story_3", "And every roof you see stands on what they built. Happy Founders' Day!"),
            Map.entry("treat", "Here, have a treat! Happy Founders' Day!"),
            Map.entry("harvest_gift", "Happy Harvest Day! Take some, there's plenty."),
            Map.entry("sowing_thanks", "Thanks for helping with the planting!"),
            Map.entry("closed_remembrance", "Not today, friend. It's Remembrance Day. Come back tomorrow."),
            Map.entry("cured", "Oh, I feel so much better. Thank you!"),
            Map.entry("intro_rival", "Hmph. A friend of theirs, are you?"),
            Map.entry("vandal_seen", "Hey! Stop wrecking that!"),
            Map.entry("hs_found", "Aww, you found me!"),
            Map.entry("hs_lost", "Hehe! You'll never find me! ...Okay, here I am!"),
            Map.entry("guard_warning", "I've had a complaint about you. Consider this a warning."),
            Map.entry("guard_fine", "Complaints about you. That's a fine; pay me here."),
            Map.entry("debt_paid", "Thank you, that's fair."), Map.entry("debt_part", "That's a start."),
            Map.entry("debt_reminder", "You still owe me for that trip, you know."),
            Map.entry("debt_unpaid", "You never paid me. I won't forget that."));

    private Reactions() {
    }

    private static final class Pending {
        final java.util.List<String[]> items = new java.util.ArrayList<>();
        long last;
    }

    private static final Map<Integer, Pending> PENDING = new java.util.HashMap<>();

    /** Client tick: answer gifts once nothing more has been handed over for a moment (1.5 s). */
    static void tick(Minecraft mc) {
        if (PENDING.isEmpty() || mc.level == null || mc.player == null) {
            if (mc.level == null) {
                PENDING.clear();
            }
            return;
        }
        long now = ActionTextApi.tickNow();
        var it = PENDING.entrySet().iterator();
        while (it.hasNext()) {
            var en = it.next();
            Pending pend = en.getValue();
            if (now - pend.last < 30) {
                continue;
            }
            it.remove();
            if (!(mc.level.getEntity(en.getKey()) instanceof Mob mob) || !mob.isAlive()) {
                continue;
            }
            if (pend.items.size() == 1) {
                react(mob, pend.items.get(0)[0], pend.items.get(0)[1]);
            } else {
                reactToMany(mob, pend.items);
            }
        }
    }

    private static String what(String kind) {
        return switch (kind) {
            case "gift_eat" -> "you eat them";
            case "gift_eat_favorite" -> "your favorite food! you eat them happily";
            case "gift_drink" -> "you drink them";
            case "gift_hold" -> "you take them to carry";
            case "gift_wear" -> "you put them on";
            case "gift_keep" -> "you keep them";
            case "gift_tip" -> "just as a gift";
            case "gift_gross" -> "gross, you refuse them";
            case "gift_poison" -> "harmful, you refuse them";
            case "gift_odd" -> "not something you drink, you refuse them";
            case "gift_child" -> "not for a child, you refuse them";
            case "gift_full" -> "your hands are full, you refuse them";
            default -> "you take them";
        };
    }

    /** One reaction to a run of gifts: "(Highverve hands you, one after another: 6 Bread (you eat them)...)". */
    private static void reactToMany(Mob mob, java.util.List<String[]> items) {
        Minecraft mc = Minecraft.getInstance();
        if (!Persona.speaksWords(mob) || mob.distanceTo(mc.player) > 32) {
            return;
        }
        Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        for (String[] i : items) {
            String name = i[1].replaceFirst("(?i)^(an?|some|the)\\s+", "");
            counts.merge(i[0] + "|" + name, 1, Integer::sum);
        }
        java.util.List<String> parts = new java.util.ArrayList<>();
        String lastKind = null;
        for (var en : counts.entrySet()) {
            String[] k = en.getKey().split("\\|", 2);
            parts.add(en.getValue() + " " + k[1] + " (" + what(k[0]) + ")");
            lastKind = k[0];
        }
        String you = mc.player.getName().getString();
        if (Ai.enabled()) {
            Talk.react(mob, "(" + you + " hands you, one after another: " + String.join(", ", parts)
                    + ". React once to all of it, briefly.)");
        } else {
            String c = CANNED.get(lastKind);
            if (c != null) {
                Talk.speak(mob, c); // into the talk box, if it's open
            }
        }
    }

    /** From the server thread: hop to the client and react. */
    static void onEvent(Mob serverMob, Player serverPlayer, String kind, String detail) {
        int id = serverMob.getId();
        Minecraft mc = Minecraft.getInstance();
        if (kind.equals("converted")) {
            java.util.UUID to = serverMob.getUUID();
            mc.execute(() -> {
                try {
                    Memory.migrate(java.util.UUID.fromString(detail), to);
                } catch (IllegalArgumentException ignored) {
                    // bad id
                }
            });
            return;
        }
        mc.execute(() -> {
            if (mc.level == null || mc.player == null) {
                return;
            }
            Entity e = mc.level.getEntity(id);
            if (!(e instanceof Mob mob) || !mob.isAlive()) {
                return;
            }
            if (kind.equals("crowd")) {
                // scripted crowd chatter: never the AI, and never over someone mid-conversation
                if (ActionTextApi.enabled() && !ActionTextApi.hasBubble(mob) && !Chatter.isInConversation(mob)) {
                    String line = CrowdLines.pick(detail);
                    if (line != null) {
                        ActionTextApi.flash(mob, line, 50 + line.length() * 2);
                    }
                }
                return;
            }
            if (kind.equals("gift_poison")) {
                Voice.grudge(mob, "poison", "tried to make you drink a harmful potion");
            }
            if (kind.startsWith("gift_")) {
                // several gifts in a row get one answer, once the handing-over stops
                Pending pend = PENDING.computeIfAbsent(id, k -> new Pending());
                pend.items.add(new String[] {kind, detail});
                pend.last = ActionTextApi.tickNow();
                return;
            }
            react(mob, kind, detail);
        });
    }

    /** Things done to the mob that it holds against the traveler, named. */
    private static void grudge(Mob mob, String kind, String detail) {
        String d = detail == null ? "" : detail.replaceAll("\\|.*", "").trim();
        switch (kind) {
            case "struck" -> Voice.grudge(mob, "struck", "hit you");
            case "theft_own" -> Voice.grudge(mob, "theft", "took " + (d.isEmpty() ? "things" : d) + " from your own chest");
            case "theft_seen" -> Voice.grudge(mob, "theft", "helped themselves to " + (d.isEmpty() ? "things" : d)
                    + " from a chest that wasn't theirs");
            case "debt_unpaid" -> Voice.grudge(mob, "debt", "never paid the " + d + " emeralds they owed you");
            case "loan_default" -> Voice.grudge(mob, "debt", "never paid back the " + d + " emeralds you lent them");
            case "escort_abandoned" -> Voice.grudge(mob, "abandoned", "left you alone out in the dark");
            case "sign_vandal" -> Voice.grudge(mob, "vandal", "scrawled on a sign in the village");
            case "sign_defaced" -> Voice.grudge(mob, "vandal", "defaced one of the village's signs");
            default -> {
            }
        }
    }

    /** The mob agreed to something it then couldn't do: have it say so instead of silently not doing it. */
    static void refused(int entityId, String verb, String why) {
        String what = switch (verb) {
            case "FOLLOW" -> "go with them";
            case "GUIDE" -> "guide them there";
            case "PAY" -> "pay them";
            case "LEND" -> "lend them emeralds";
            case "SELL" -> "sell that to them";
            case "INTRODUCE" -> "introduce them to someone";
            case "HAND_OVER" -> "hand over emeralds";
            case "CALL_GUARDS" -> "call the guards";
            case "CONFESS" -> "hear their confession";
            case "HIDE_AND_SEEK" -> "play hide and seek";
            case "REMEDY" -> "give them a remedy";
            case "SERVICE" -> "give them community service";
            case "JAIL" -> "take them to jail";
            case "COMMISSION" -> "take their order for a house";
            case "CHARTER" -> "sell them a village charter";
            case "BUILD" -> "have the village build that";
            case "BUY_HOUSE", "BUYHOUSE", "BUY HOUSE" -> "sell them a house";
            case "SELL_HOUSE", "SELLHOUSE", "SELL HOUSE" -> "buy their house";
            default -> null;
        };
        if (what == null || why.equals("already_there") || why.equals("already_gave")) {
            return;
        }
        String reason = switch (why) {
            case "night" -> "it's late, and you're heading home to bed";
            case "dislike" -> "you don't trust them enough after all";
            case "child" -> "you're a child and your parents wouldn't allow it";
            case "too_far" -> "it's much too far for you";
            case "unknown_place" -> "you realize you aren't sure where that is";
            case "nothing_to_sell" -> "you realize you don't actually have that to sell";
            case "unknown_person" -> "you realize you don't know anyone by that name around here";
            case "already_lent" -> "you've already lent emeralds out and can't spare more";
            case "guard_duty" -> "you can't leave your post";
            case "broke" -> "you have no emeralds left to spare today";
            case "already_gave" -> "you already handed over everything they're getting today";
            case "not_scared" -> "you're not actually in any danger, so you think better of it";
            case "working" -> "you're in the middle of your work and can't leave it";
            case "busy" -> "you're already busy helping someone else";
            case "no_guard" -> "there's no guard close enough to hear you";
            case "too_soon" -> "you only just called them; they're already dealing with it";
            case "nobody_sick" -> "you realize nobody is actually sick right now";
            case "nowhere" -> "you can't think of a good hiding spot around here";
            case "playing" -> "you're already in the middle of a game";
            case "already_confessed" -> "you already heard their confession today; once a day is enough";
            case "nothing_owed" -> "they don't actually owe the village anything";
            case "no_cell" -> "every jail cell is taken (or the village has none), so there's nowhere to put them";
            case "not_elder" -> "only the village elder deals in houses";
            case "none_for_sale" -> "there's no empty house of that kind for sale right now";
            case "low_standing" -> "the village doesn't trust them enough for that yet";
            case "no_house" -> "they don't own a house in this village";
            case "wish_pending" -> "the village is already building something an Advisor asked for; one at a time";
            case "unknown_building" -> "the villagers don't know how to build anything like that";
            case "village_full" -> "the village has grown as big as it can";
            default -> "you can't right now";
        };
        String canned = switch (why) {
            case "night" -> NIGHT[RNG.nextInt(NIGHT.length)];
            case "unknown_place" -> "Hmm, I'm not sure where that is after all.";
            case "working" -> "Sorry, I'm in the middle of my work.";
            case "busy" -> "Sorry, I'm already helping someone.";
            case "no_guard" -> "Guards! ...Where are the guards when you need them?";
            default -> "On second thought, I can't.";
        };
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.level == null || !(mc.level.getEntity(entityId) instanceof Mob mob) || !mob.isAlive()) {
                return;
            }
            if (Ai.enabled()) {
                Talk.react(mob, "(You said you would " + what + ", but you can't: " + reason
                        + ". Tell " + mc.player.getName().getString() + " so, briefly.)");
            } else {
                ActionTextApi.say(mob, canned);
            }
        });
    }

    private static void react(Mob mob, String kind, String detail) {
        Minecraft mc = Minecraft.getInstance();
        boolean speaks = Persona.speaksWords(mob);
        grudge(mob, kind, detail);
        if (kind.equals("struck")) {
            if (speaks) {
                String[] l = Life.isGuard(mob) ? STRUCK_GUARD : STRUCK;
                ActionTextApi.say(mob, l[RNG.nextInt(l.length)]);
            } else {
                String c = ActionTextApi.cannedLine(mob, "hurt", "idle");
                ActionTextApi.flash(mob, c != null ? c : "\\*grumble\\*", 50);
            }
            return;
        }
        if (kind.equals("neighbor_known")) {
            Names.learn(mob, mc.player.getName().getString());
            return;
        }
        if (kind.equals("kid_called")) {
            if (speaks) {
                String[] l = {"%s! Time to come home!", "%s! Come home now!", "%s, leave the traveler be and come home!",
                        "%s! Supper's ready!"};
                ActionTextApi.say(mob, String.format(l[RNG.nextInt(l.length)], detail));
            }
            return;
        }
        if (kind.equals("kid_follow")) {
            if (speaks && RNG.nextBoolean()) {
                String[] l = {"Where are you going?", "Can I come too?", "Hehe!", "Wait for me!"};
                ActionTextApi.flash(mob, l[RNG.nextInt(l.length)], 60);
            }
            return;
        }
        if (kind.equals("banish_push")) {
            ActionTextApi.say(mob, BANISH[RNG.nextInt(BANISH.length)]);
            return;
        }
        if (kind.equals("accident")) {
            if (speaks) {
                String[] l = Life.isGuard(mob) ? ACCIDENT_GUARD : ACCIDENT;
                ActionTextApi.say(mob, l[RNG.nextInt(l.length)]);
            } else {
                String c = ActionTextApi.cannedLine(mob, "hurt", "idle");
                ActionTextApi.flash(mob, c != null ? c : "\\*grumble\\*", 50);
            }
            return;
        }
        if (mob.distanceTo(mc.player) > 32 && !kind.startsWith("gift") && !kind.startsWith("paid")) {
            return; // too far away to hear it
        }
        if (!speaks) {
            return;
        }
        String you = mc.player.getName().getString();
        String event;
        if (kind.equals("guide_stuck")) {
            String[] parts = detail.split("\\|", 2);
            event = "(You can't find a way on toward the " + (parts.length > 1 ? parts[1] : "place") + "; it's still "
                    + parts[0] + " from here. Tell " + you + " which way to go on alone, and that you're heading back home.)";
        } else {
            String fmt = EVENTS.get(kind);
            if (fmt == null) {
                return;
            }
            String d = detail;
            int owed = 0;
            if (kind.startsWith("guide_arrived") && detail.contains("|")) {
                d = detail.substring(0, detail.indexOf('|'));
                try {
                    owed = Integer.parseInt(detail.substring(detail.indexOf('|') + 1).trim());
                } catch (NumberFormatException ignored) {
                    owed = 0;
                }
            }
            if (kind.startsWith("guard_") && !kind.equals("guard_fled")) {
                String[] b = detail.split("\\|", 3);
                String caller = b[0];
                String why = b.length > 1 ? b[b.length - 1] : "making trouble";
                String vouch = kind.equals("guard_question") && b.length == 3 ? b[1] : "";
                event = switch (kind) {
                    case "guard_question" -> "(You're a guard. " + caller + " complained about " + you + " (" + why
                            + "). You've walked over to question " + you + ". Ask what happened, in a sentence or two;"
                            + " don't decide anything yet." + (vouch.isEmpty() ? "" : " As you arrive, " + vouch
                            + " speak" + (vouch.contains(" and ") ? "" : "s") + " up for " + you
                            + ", saying they're a good sort.") + ")";
                    case "guard_hears" -> "(You're a guard. " + caller + " called you over and complains that " + you
                            + " " + why.replaceFirst("(?i)^(that\\s+)?(they|he|she)\\s+", "") + ". You hear them out."
                            + " Answer " + caller + " (not " + you + ") in one sentence: you'll go and have a word"
                            + " with " + you + ".)";
                    case "guard_fine" -> "(You're a guard. " + caller + " complained about " + you + " (" + why
                            + "). You've walked over to question them about it. Ask what happened, and tell them it"
                            + " costs them a fine of " + (b.length > 2 ? b[1] : "1") + " emeralds this time; they can pay"
                            + " you right here by handing you emeralds. Stern, but not hostile.)";
                    default -> "(You're a guard. " + caller + " complained about " + you + " (" + why + ")."
                            + " You've walked over to question them about it. Ask what happened, hear them, and let"
                            + " them off with a firm warning this time. Stern, but not hostile.)";
                };
            } else if (kind.equals("burglary_caught")) {
                String[] b = detail.split("\\|", 2);
                boolean armed = b.length > 1 && b[1].equals("armed");
                event = String.format(fmt, you, b[0], armed ? "They have a weapon in hand: order them to put it down."
                        : "They're empty-handed, so don't mention a weapon.");
            } else if (kind.equals("request_done")) {
                String[] b = detail.split("\\|", 2); // reward|item
                event = b.length == 2 ? String.format(fmt, you, b[1], b[0]) : String.format(fmt, you, detail, "a few");
            } else if (kind.equals("lost_item") || kind.equals("lost_returned") || kind.equals("villager_trade") || kind.equals("baby")
                    || kind.equals("key_sold") || kind.equals("burglary_seized")) {
                Object[] args = new Object[4];
                args[0] = you;
                String[] b = detail.split("\\|", 3);
                for (int i = 0; i < 3; i++) {
                    args[i + 1] = i < b.length ? b[i] : "";
                }
                event = String.format(fmt, args);
            } else if (kind.startsWith("bought")) {
                String[] b = detail.split("\\|", 3); // paid|asked|item
                event = b.length == 3 ? String.format(fmt, you, b[2], b[0], b[1]) : String.format(fmt, you, detail, "", "");
            } else {
                event = String.format(fmt, you, d);
            }
            if (owed > 0) {
                event = event.substring(0, event.length() - 1) + " They agreed to pay you " + owed
                        + " emeralds for it; ask for them now.)";
            }
        }
        if (Ai.enabled()) {
            Talk.react(mob, event);
        } else {
            String c = CANNED.get(kind);
            if (c != null) {
                Talk.speak(mob, c); // into the talk box, if it's open
            }
        }
    }
}
