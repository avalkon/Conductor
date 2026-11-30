package org.lotro.conductor;

import java.io.IOException;
import java.util.*;

/** Direct-to-anchor routing; anchors never receive follow requests. */
final class NamedFollow {
    record Plan(List<CharacterInfo> anchors,List<CharacterInfo> followers,String names) {}
    static void validateName(String name) throws IOException {
        if(name==null || !name.matches("[\\p{L}\\p{N}'-]{1,40}"))throw new IOException("Invalid follow character name");
    }
    static List<String> names(String field) throws IOException {
        if(field==null || field.length()>2048)throw new IOException("Invalid follow anchor list");
        List<String> out=new ArrayList<>(); Set<String> seen=new HashSet<>();
        for(String name:field.split(",",-1)) {
            validateName(name);
            if(!seen.add(name.toLowerCase(Locale.ROOT)))throw new IOException("Duplicate follow anchor name");
            out.add(name);
        }
        return List.copyOf(out);
    }
    static Plan plan(List<CharacterInfo> roster,CharacterInfo leader,List<String> backups) throws IOException {
        if(leader==null)throw new IOException("Choose a registered leader");
        List<CharacterInfo> anchors=new ArrayList<>();
        roster.stream().filter(c->c.key().equals(leader.key())).findFirst().ifPresent(anchors::add);
        for(String key:backups)for(CharacterInfo c:roster)
            if(c.key().equals(key)&&anchors.stream().noneMatch(a->a.key().equals(key)))anchors.add(c);
        if(anchors.isEmpty())throw new IOException("Selected leader and backup anchors are not registered; choose a present leader");
        for(CharacterInfo a:anchors) {
            validateName(a.name());
            if(roster.stream().filter(c->c.name().equalsIgnoreCase(a.name())).count()!=1)
                throw new IOException("Ambiguous follow anchor name: "+a.name());
        }
        String field=String.join(",",anchors.stream().map(CharacterInfo::name).toList()); names(field);
        Set<String> keys=new HashSet<>(anchors.stream().map(CharacterInfo::key).toList());
        return new Plan(List.copyOf(anchors),roster.stream().filter(c->!keys.contains(c.key())).toList(),field);
    }
    interface Attempt { boolean targetAndFollow(String name) throws Exception; }
    static String attempt(String field,String self,Attempt action) throws Exception {
        for(String name:names(field)) {
            if(name.equalsIgnoreCase(self))continue;
            if(action.targetAndFollow(name))return name;
        }
        throw new IOException("No eligible follow target selected; no /follow sent");
    }
}
