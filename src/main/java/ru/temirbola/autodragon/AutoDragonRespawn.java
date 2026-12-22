package ru.temirbola.autodragon;

import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;

public final class AutoDragonRespawn extends JavaPlugin {
    private long deadline;
    private boolean paused;
    private long pausedRemaining;
    private boolean enabled;
    private long interval;
    private Object schedulerTask;
    private final Set<String> worlds = new HashSet<>();
    private File stateFile;

    @Override public void onEnable() {
        saveDefaultConfig();
        interval = getConfig().getLong("respawn.interval-seconds", 3600);
        enabled = getConfig().getBoolean("respawn.enabled", true);
        for (String w : getConfig().getStringList("respawn.worlds")) worlds.add(w);
        if (worlds.isEmpty()) worlds.add("world_the_end");
        stateFile = new File(getDataFolder(), "data.properties");
        loadState();
        registerDragonDeath();
        startTicker();
        getLogger().info("AutoDragonRespawn enabled. Interval=" + interval + "s");
    }

    @Override public void onDisable() { saveState(); cancelTicker(); }

    private void loadState() {
        try {
            if (stateFile.exists()) {
                Properties p=new Properties(); try(FileInputStream in=new FileInputStream(stateFile)){p.load(in);}
                deadline=Long.parseLong(p.getProperty("deadline","0"));
                paused=Boolean.parseBoolean(p.getProperty("paused","false"));
                pausedRemaining=Long.parseLong(p.getProperty("remaining","0"));
            }
        } catch(Exception e){getLogger().warning("Could not load timer state: "+e.getMessage());}
        if(deadline==0 && enabled) deadline=System.currentTimeMillis()+interval*1000L;
    }
    private void saveState() {
        try {
            getDataFolder().mkdirs();
            Properties p=new Properties();p.setProperty("deadline",Long.toString(deadline));
            p.setProperty("paused",Boolean.toString(paused));p.setProperty("remaining",Long.toString(pausedRemaining));
            try(FileOutputStream out=new FileOutputStream(stateFile)){p.store(out,"AutoDragonRespawn state");}
        } catch(Exception e){getLogger().warning("Could not save timer state: "+e.getMessage());}
    }
    private void startTicker() {
        try {
            Class<?> bukkit=Class.forName("org.bukkit.Bukkit");
            Object scheduler=bukkit.getMethod("getScheduler").invoke(null);
            Class<?> plugin=Class.forName("org.bukkit.plugin.Plugin");
            Runnable tick=()->{
                try {
                    if(!enabled || paused || deadline<=0)return;
                    long left=deadline-System.currentTimeMillis();
                    if(left<=0){spawnDragons(); deadline=System.currentTimeMillis()+interval*1000L; saveState();}
                    else if(left<=30000 && left>0 && left%1000<50) broadcast("§dЭндер-дракон появится через §e"+format(left/1000));
                } catch(Throwable ex){getLogger().warning("Timer error: "+ex.getMessage());}
            };
            schedulerTask=scheduler.getClass().getMethod("runTaskTimer",plugin,Runnable.class,long.class,long.class).invoke(scheduler,this,tick,20L,20L);
        } catch(Exception e){getLogger().severe("Could not start timer: "+e.getMessage());}
    }
    private void cancelTicker(){try{if(schedulerTask!=null)schedulerTask.getClass().getMethod("cancel").invoke(schedulerTask);}catch(Exception ignored){}}
    private void registerDragonDeath() {
        try {
            Class<?> listenerClass=Class.forName("org.bukkit.event.Listener");
            Class<?> executorClass=Class.forName("org.bukkit.plugin.EventExecutor");
            Class<?> eventClass=Class.forName("org.bukkit.event.entity.EntityDeathEvent");
            Class<?> priorityClass=Class.forName("org.bukkit.event.EventPriority");
            Object listener=Proxy.newProxyInstance(listenerClass.getClassLoader(),new Class[]{listenerClass},(p,m,a)->null);
            Object executor=Proxy.newProxyInstance(executorClass.getClassLoader(),new Class[]{executorClass},(p,m,a)->{
                Object event=a[1];
                Object entity=event.getClass().getMethod("getEntity").invoke(event);
                String type=String.valueOf(entity.getClass().getMethod("getType").invoke(entity));
                if(type.equals("ENDER_DRAGON")){
                    Object world=entity.getClass().getMethod("getWorld").invoke(entity);
                    String name=String.valueOf(world.getClass().getMethod("getName").invoke(world));
                    if(worlds.contains(name) && enabled){deadline=System.currentTimeMillis()+interval*1000L;paused=false;saveState();broadcast("§dЭндер-дракон побеждён! §7Следующее возрождение через §e"+format(interval));}
                }
                return null;
            });
            Object priority=Enum.valueOf((Class)priorityClass,"NORMAL");
            Class<?> pluginManager=Class.forName("org.bukkit.plugin.PluginManager");
            Object pm=Class.forName("org.bukkit.Bukkit").getMethod("getPluginManager").invoke(null);
            pluginManager.getMethod("registerEvent",Class.class,listenerClass,priorityClass,executorClass,Class.forName("org.bukkit.plugin.Plugin")).invoke(pm,eventClass,listener,priority,executor,this);
        } catch(Exception e){getLogger().warning("Dragon death listener registration failed: "+e.getMessage());}
    }
    private void spawnDragons(){
        try{
            Object server=Class.forName("org.bukkit.Bukkit").getMethod("getServer").invoke(null);
            Object ws=server.getClass().getMethod("getWorlds").invoke(server);
            for(Object world:(Iterable<?>)ws){
                String name=String.valueOf(world.getClass().getMethod("getName").invoke(world));
                if(!worlds.contains(name))continue;
                boolean alive=false;
                Object entities=world.getClass().getMethod("getEntities").invoke(world);
                for(Object ent:(Iterable<?>)entities)if(String.valueOf(ent.getClass().getMethod("getType").invoke(ent)).equals("ENDER_DRAGON"))alive=true;
                if(!alive){
                    Object loc=world.getClass().getMethod("getSpawnLocation").invoke(world);
                    Class<?> entityType=Class.forName("org.bukkit.entity.EntityType");
                    Object dragon=Enum.valueOf((Class)entityType,"ENDER_DRAGON");
                    world.getClass().getMethod("spawnEntity",Class.forName("org.bukkit.Location"),entityType).invoke(world,loc,dragon);
                }
            }
            broadcast("§d§lTELLOWORLD §7Эндер-дракон возродился!");
        }catch(Exception e){getLogger().warning("Dragon spawn failed: "+e.getMessage());}
    }
    private void broadcast(String msg){try{Class.forName("org.bukkit.Bukkit").getMethod("broadcastMessage",String.class).invoke(null,msg);}catch(Exception ignored){}}
    private long remaining(){return paused?pausedRemaining:Math.max(0,(deadline-System.currentTimeMillis()+999)/1000);}
    private String format(long s){long h=s/3600,m=(s%3600)/60,x=s%60;return h>0?String.format("%02d:%02d:%02d",h,m,x):String.format("%02d:%02d",m,x);}
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args){
        if(!sender.hasPermission("autodragon.admin") && !(args.length==0 || args[0].equalsIgnoreCase("time"))){sender.sendMessage("§cНет прав.");return true;}
        if(args.length==0 || args[0].equalsIgnoreCase("time")){sender.sendMessage("§dДо возрождения дракона: §e"+format(remaining()));return true;}
        switch(args[0].toLowerCase()){
            case "respawn": spawnDragons(); deadline=System.currentTimeMillis()+interval*1000L;saveState();sender.sendMessage("§aКоманда возрождения выполнена.");break;
            case "reset": deadline=System.currentTimeMillis()+interval*1000L;paused=false;saveState();sender.sendMessage("§aТаймер сброшен.");break;
            case "settime": if(args.length<2){sender.sendMessage("§c/dragon settime <секунды>");break;} try{interval=Math.max(1,Long.parseLong(args[1]));deadline=System.currentTimeMillis()+interval*1000L;paused=false;saveState();sender.sendMessage("§aИнтервал установлен: "+interval+" сек.");}catch(NumberFormatException e){sender.sendMessage("§cВведите число.");}break;
            case "pause": if(!paused){pausedRemaining=Math.max(0,deadline-System.currentTimeMillis());paused=true;saveState();}sender.sendMessage("§eТаймер на паузе.");break;
            case "resume": if(paused){deadline=System.currentTimeMillis()+pausedRemaining;paused=false;saveState();}sender.sendMessage("§aТаймер продолжен.");break;
            case "kill": try{Object b=Class.forName("org.bukkit.Bukkit").getMethod("getServer").invoke(null);for(Object w:(Iterable<?>)b.getClass().getMethod("getWorlds").invoke(b))for(Object ent:(Iterable<?>)w.getClass().getMethod("getEntities").invoke(w))if(String.valueOf(ent.getClass().getMethod("getType").invoke(ent)).equals("ENDER_DRAGON"))ent.getClass().getMethod("remove").invoke(ent);}catch(Exception e){sender.sendMessage("§cОшибка: "+e.getMessage());}break;
            case "reload": reloadConfig();interval=getConfig().getLong("respawn.interval-seconds",interval);enabled=getConfig().getBoolean("respawn.enabled",enabled);sender.sendMessage("§aКонфигурация перезагружена.");break;
            case "menu": sender.sendMessage("§dAutoDragonRespawn §7| GUI будет добавлен в следующей версии.");break;
            case "top": sender.sendMessage("§7Статистика убийств будет добавлена в следующей версии.");break;
            default: sender.sendMessage("§d/dragon [time|respawn|reset|settime|pause|resume|kill|reload|menu|top]");
        }return true;
    }
}