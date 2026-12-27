package ru.raketo4ka.ryadom.net;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Для автоматического запроса нужен свежий ответ именно связанного ПК.
 * Ни имя, ни совпадение адресов, ни доступ через VPS не подтверждают присутствие в Wi-Fi. */
public final class MirrorChoices {
    private MirrorChoices() {}
    public static final class Target {
        public final Pc pc;
        public final Discovery.Found hit;
        private Target(Pc pc,Discovery.Found hit){this.pc=pc;this.hit=hit;}
    }
    public static List<Target> current(List<Pc> saved, Iterable<Discovery.Found> found, long now, long ttl) {
        ArrayList<Target> result=new ArrayList<>();
        Set<String> used=new HashSet<>();
        for(Pc pc:saved){
            if(pc.training || pc.token.isEmpty() || !used.add(pc.token))continue;
            Discovery.Found best=null;
            for(Discovery.Found f:found){
                if(now < f.sigAt || now-f.sigAt >= ttl || !f.signed.contains(pc.token)) continue;
                if(best==null || f.sigAt>best.sigAt)best=f;
            }
            if(best!=null)result.add(new Target(pc,best));
        }
        return result;
    }
}
