package net.neoforged.neoforge.entity;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;

public abstract class PartEntity extends Entity {
    private Entity parent;

    public PartEntity(EntityType<?> type, Level level) {
        super(type, level);
    }

    public Entity getParent() {
        return parent;
    }

    public void setParent(Entity parent) {
        this.parent = parent;
    }
}
