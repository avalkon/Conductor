package org.lotro.conductor;

import java.io.IOException;
import java.util.*;

/** Selection-scoped transition cohorts. The owning agent determines membership
 * using successful local quickslot history, not an instrument hint or stale bridge.
 * Once classified, the same switchers receive both /music toggles even after Equip. */
final class SetlistTransition {
    static final String SYNC_SAME="SETLIST_SYNC_SAME";
    static final String MUSIC_SWITCH="SETLIST_MUSIC_SWITCH";
    static final String EQUIP_SWITCH="SETLIST_EQUIP_SWITCH";
    static final String SYNC_SWITCHED="SETLIST_SYNC_SWITCHED";
    static boolean isAction(String kind) {
        return Set.of(SYNC_SAME,MUSIC_SWITCH,EQUIP_SWITCH,SYNC_SWITCHED).contains(kind);
    }
    static boolean isSync(String kind) { return SYNC_SAME.equals(kind)||SYNC_SWITCHED.equals(kind); }
    static String stateKind(String kind) {
        if(isSync(kind))return "PREPARE";
        if(MUSIC_SWITCH.equals(kind))return "MUSIC";
        if(EQUIP_SWITCH.equals(kind))return "EQUIP_CHANGED";
        return kind;
    }
    record Requirement(int track, String instrument) {
        Requirement {
            if(track<1 || track>9999 || instrument==null || instrument.isBlank() || instrument.length()>150)
                throw new IllegalArgumentException("Invalid setlist transition requirement");
            instrument=instrument.strip();
        }
        String encode(String token) {return track+"|"+token+"|"+instrument;}
    }
    record Request(String token, Requirement requirement,String path,String hash) {
        static Request parse(String field,String path,String hash) throws IOException {
            try {
                String[] pieces=field.split("\\|",3);
                if(pieces.length!=3 || !CommandFocusTracker.validToken(pieces[1]))
                    throw new IllegalArgumentException("Invalid token");
                Music.validateGamePath(path);
                if(hash==null || !hash.matches("[a-fA-F0-9]{64}"))throw new IllegalArgumentException("Invalid hash");
                return new Request(pieces[1],new Requirement(Integer.parseInt(pieces[0]),pieces[2]),path,hash);
            } catch(IllegalArgumentException e) {throw new IOException("Invalid setlist transition request",e);}
        }
    }
    record Group(Request request, Shortcut shortcut, boolean switching, boolean valid) {}
    static final class Tracker {
        private final Map<String,Group> groups=new HashMap<>();
        private static String key(String name){return name.strip().toLowerCase(Locale.ROOT);}
        synchronized Group classify(String character,Request request,Shortcut shortcut,boolean alreadyCorrect) throws IOException {
            String key=key(character);
            Group prior=groups.get(key);
            if(prior==null || !prior.request().token().equals(request.token())) {
                Group next=new Group(request,shortcut,!alreadyCorrect,true);
                groups.put(key,next);
                return next;
            }
            if(!prior.valid() || !prior.request().equals(request) || !prior.shortcut().equals(shortcut))
                throw new IOException("Setlist transition changed for "+character+"; reselect the setlist song before restarting");
            return prior;
        }
        synchronized void invalidate(String character) {
            groups.computeIfPresent(key(character),(k,g)->new Group(g.request(),g.shortcut(),g.switching(),false));
        }
    }
}
