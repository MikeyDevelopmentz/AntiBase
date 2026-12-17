package mikey.me.antiBase;

import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockSupport;
import org.bukkit.block.data.BlockData;

final class BlockOcclusion {
    private static final BlockFace[] FACES = {BlockFace.DOWN, BlockFace.UP, BlockFace.NORTH,
            BlockFace.SOUTH, BlockFace.WEST, BlockFace.EAST};
    private BlockOcclusion() { }

    static int classify(BlockData data) {
        if (data.isOccluding()) {
            // Paper's isOccluding() only means a block can occlude, so partial shapes need a full-cube face check
            // The isFaceSturdy(FULL) check is state-aware and works without live world access
            for (BlockFace face : FACES) if (!data.isFaceSturdy(face, BlockSupport.FULL)) return 2;
            return 1;
        }
        return switch (data.getMaterial().name()) {
            case "AIR", "CAVE_AIR", "VOID_AIR" -> 0;
            default -> 2;
        };
    }
}
