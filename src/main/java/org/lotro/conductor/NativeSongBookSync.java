package org.lotro.conductor;

import java.awt.*;
import java.awt.event.InputEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

/** Experimental native SongBook3 quickslot activation. All screen reading and input
 * stays on the owning computer and within its serialized game input queue. */
final class NativeSongBookSync {
    enum Phase {
        SYNC(0xf4e316), WAIT(0x157cf1), INFO(0x1bea52), DONE(0x9c30ec), ERROR(0xf15715), TARGET(0x36b7f9), FOLLOW(0xf9a64a), MISS(0x8394b5);
        final int rgb;
        Phase(int rgb) { this.rgb=rgb; }
    }
    record Marker(Point point, int tile, Phase phase) {}
    private static final int HEADER=0x13eecc, SECOND=0xf134d6, END=0xdd9b28;

    static int nibble(int n) {
        int[] values={32,104,176,248};
        return (values[n/4]<<16)|(values[n%4]<<8)|96;
    }
    private static boolean near(int a,int b) {
        return Math.abs(((a>>16)&255)-((b>>16)&255))<=12
            && Math.abs(((a>>8)&255)-((b>>8)&255))<=12
            && Math.abs((a&255)-(b&255))<=12;
    }
    /** Match complete nonce, phase and framing; no coordinates from remote clients. */
    static Marker find(BufferedImage image,String nonce) throws IOException {
        if(!nonce.matches("[0-9a-f]{6}"))throw new IOException("Invalid pad challenge");
        int w=image.getWidth(),h=image.getHeight();
        int[] pixels=image.getRGB(0,0,w,h,null,0,w);
        int[] pattern=new int[10];
        pattern[0]=HEADER;pattern[1]=SECOND;pattern[9]=END;
        for(int i=0;i<6;i++)pattern[i+2]=nibble(Character.digit(nonce.charAt(i),16));
        Marker found=null;
        for(int y=0;y<h-6;y++)for(int x=0;x<w-60;x++) {
            int at=y*w+x;
            if(!near(pixels[at],HEADER)||(x>0&&near(pixels[at-1],HEADER))||(y>0&&near(pixels[at-w],HEADER)))continue;
            int tile=1;
            while(tile<=20&&x+tile<w&&near(pixels[at+tile],HEADER))tile++;
            if(tile<6||tile>20||x+tile*10>w||y+tile>h)continue;
            Phase phase=null;
            for(Phase p:Phase.values())if(near(pixels[(y+tile/2)*w+x+8*tile+tile/2],p.rgb))phase=p;
            if(phase==null)continue;
            pattern[8]=phase.rgb;
            boolean match=true;
            for(int i=0;i<10&&match;i++) {
                int left=x+i*tile;
                for(int dy:new int[]{1,tile/2,tile-2})for(int dx:new int[]{1,tile/2,tile-2}) {
                    if(!near(pixels[(y+dy)*w+left+dx],pattern[i]))match=false;
                }
            }
            if(!match)continue;
            if(found!=null)throw new IOException("Multiple matching SongBook pads; no click sent");
            // First tile lies directly over the click-through native quickslot.
            found=new Marker(new Point(x+tile/2,y+tile/2),tile,phase);
        }
        return found;
    }

    interface Surface {
        Rectangle foreground() throws Exception;
        BufferedImage capture(Rectangle bounds) throws Exception;
        void click(Point point,int tile,Rectangle expected, String nonce, Phase phase) throws Exception;
        /** Best-effort hover on DONE phase tile only; no game command/click. */
        default void dismiss(Point point,Rectangle expected) throws Exception {}
    }
    private record Observed(Rectangle bounds,Marker marker) {}
    private static Observed observe(Surface surface,String nonce) throws Exception {
        Rectangle bounds=surface.foreground();
        BufferedImage img=surface.capture(bounds);
        Marker marker=find(img,nonce);
        return marker==null?null:new Observed(bounds,marker);
    }
    private static Observed await(Surface surface,String nonce,Phase phase,long timeoutMs) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        do {
            Observed seen=observe(surface,nonce);
            if(seen!=null) {
                if(seen.marker.phase()==Phase.ERROR)throw new IOException("SongBook stopped native sync; check game chat");
                if(seen.marker.phase()==phase)return seen;
            }
            Thread.sleep(120);
        } while(System.nanoTime()<deadline);
        throw new IOException("No fresh SongBook "+phase+" acknowledgement; no further clicks. Check patch, group chat and game visibility.");
    }
    private static void activate(Surface surface,String nonce,Phase phase,long timeoutMs) throws Exception {
        activateObserved(surface,nonce,phase,await(surface,nonce,phase,timeoutMs));
    }
    private static void activateObserved(Surface surface,String nonce,Phase phase,Observed observed) throws Exception {
        // Check the exact marker again immediately before moving/clicking.
        Observed fresh=observe(surface,nonce);
        if(fresh==null||!fresh.equals(observed)||!surface.foreground().equals(observed.bounds))
            throw new IOException("SongBook pad moved or lost focus; no click sent");
        Point point=new Point(fresh.bounds.x+fresh.marker.point.x,fresh.bounds.y+fresh.marker.point.y);
        surface.click(point,fresh.marker.tile,fresh.bounds,nonce,phase);
    }
    static void runSteps(Surface surface,String nonce,long timeoutMs) throws Exception {
        activate(surface,nonce,Phase.SYNC,timeoutMs);
        activate(surface,nonce,Phase.INFO,timeoutMs);
        Observed done=await(surface,nonce,Phase.DONE,timeoutMs);
        dismiss(surface,done);
    }
    private static void dismiss(Surface surface,Observed done) {
        // The phase tile is eight cells right of the first marker tile. It
        // dismisses the pad by mouse hover after we see the actual own echo.
        // If closing fails, the plugin hides it on its own timer.
        Point close=new Point(done.bounds.x+done.marker.point.x+done.marker.tile*8,
                done.bounds.y+done.marker.point.y);
        try { surface.dismiss(close,done.bounds); }
        catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        catch(Exception ignored) { /* Acknowledged sync remains successful. */ }
    }
    /** Explicit MISS allows another anchor; unknown/timeout never does. */
    private static Observed awaitFollow(Surface surface,String nonce,Phase expected,long timeoutMs) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        do {
            Observed seen=observe(surface,nonce);
            if(seen!=null) {
                if(seen.marker.phase()==Phase.ERROR)throw new IOException("SongBook stopped targeting; check game chat");
                if(seen.marker.phase()==expected || seen.marker.phase()==Phase.MISS)return seen;
            }
            Thread.sleep(120);
        } while(System.nanoTime()<deadline);
        throw new IOException("No fresh SongBook "+expected+" acknowledgement; no further input");
    }
    static boolean followSteps(Surface surface,String nonce,long timeoutMs) throws Exception {
        Observed target=awaitFollow(surface,nonce,Phase.TARGET,timeoutMs);
        if(target.marker.phase()==Phase.MISS){dismiss(surface,target);return false;}
        activateObserved(surface,nonce,Phase.TARGET,target);
        Observed ready=awaitFollow(surface,nonce,Phase.FOLLOW,timeoutMs);
        if(ready.marker.phase()==Phase.MISS){dismiss(surface,ready);return false;}
        activateObserved(surface,nonce,Phase.FOLLOW,ready);
        // Never try another anchor after issuing /follow, even if its acknowledgement is lost.
        Observed done=await(surface,nonce,Phase.DONE,timeoutMs);
        dismiss(surface,done);
        return true;
    }
    static boolean follow(GameBackend backend,GameWindow window,String name) throws Exception {
        NamedFollow.validateName(name);
        String nonce=BridgeDiscovery.newToken().substring(0,6);
        Surface surface=robotSurface(backend,window);
        backend.sendChat(window,"/conductor target "+nonce+" "+name);
        return followSteps(surface,nonce,8000);
    }
    static void prepare(GameBackend backend,GameWindow window,String path,int part) throws Exception {
        String nonce=BridgeDiscovery.newToken().substring(0,6);
        String line="/conductor prep "+nonce+" "+path+" | "+part;
        if(line.length()>350)throw new IOException("Command line too long");
        Surface surface=robotSurface(backend,window);
        backend.sendChat(window,line);
        runSteps(surface,nonce,8000);
    }
    private static Surface robotSurface(GameBackend backend,GameWindow window) throws Exception {
        Robot robot=new Robot();
        // Robot uses the desktop coordinate system. Restrict screenshots to the
        // visible portion of the foreground game; never save or share the image.
        Rectangle desktop=new Rectangle();
        for(var device:GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices())
            desktop=desktop.union(device.getDefaultConfiguration().getBounds());
        final Rectangle screen=desktop;
        return new Surface() {
            public Rectangle foreground() throws Exception {
                Rectangle clipped=backend.foregroundBounds(window).intersection(screen);
                if(clipped.width<100||clipped.height<100)throw new IOException("Game window not visible on desktop");
                return clipped;
            }
            public BufferedImage capture(Rectangle b) { return robot.createScreenCapture(b); }
            public void dismiss(Point p,Rectangle expected) throws Exception {
                if(foreground().equals(expected) && expected.contains(p))robot.mouseMove(p.x,p.y);
            }
            public void click(Point p,int tile,Rectangle expected,String nonce,Phase phase) throws Exception {
                robot.mouseMove(p.x,p.y);
                // Revalidate after mouse motion, then send one physical click.
                Rectangle now=foreground();
                if(!now.equals(expected)||!now.contains(p))throw new IOException("Game focus or bounds changed");
                Marker marker=find(capture(now),nonce);
                if(marker==null || marker.phase()!=phase ||
                        !p.equals(new Point(now.x+marker.point.x,now.y+marker.point.y)))
                    throw new IOException("Native quickslot changed before click");
                robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
                try { Thread.sleep(35); } finally { robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK); }
                robot.mouseMove(p.x+tile*10,p.y+tile*2);
            }
        };
    }
}
