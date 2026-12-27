package com.darkforge317.goaltracker;

import com.darkforge317.goaltracker.models.Goal;
import com.darkforge317.goaltracker.models.task.ItemTask;
import net.runelite.api.Client;
import net.runelite.api.Item;
import net.runelite.api.ItemComposition;
import net.runelite.api.ItemContainer;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.events.WidgetLoaded;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.game.ItemManager;
import net.runelite.http.api.RuneLiteAPI;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CargoHoldEventTest
{
    private static final int REPAIR_KIT = 31964;
    private Client client;
    private ClientThread clientThread;
    private GoalTrackerPlugin eventPlugin;
    private final List<Runnable> later = new ArrayList<>();
    private final List<Runnable> tickEnd = new ArrayList<>();

    @BeforeEach
    void setUp()
    {
        client = mock(Client.class);
        clientThread = mock(ClientThread.class);
        ItemManager items = mock(ItemManager.class);
        ItemComposition composition = mock(ItemComposition.class);
        when(composition.getName()).thenReturn("Repair kit");
        when(composition.getPlaceholderTemplateId()).thenReturn(-1);
        when(items.getItemComposition(REPAIR_KIT)).thenReturn(composition);
        doAnswer(call -> { later.add(call.getArgument(0)); return null; }).when(clientThread).invokeLater(any(Runnable.class));
        doAnswer(call -> { tickEnd.add(call.getArgument(0)); return null; }).when(clientThread).invokeAtTickEnd(any(Runnable.class));
        eventPlugin = new GoalTrackerPlugin(client, clientThread, mock(GoalManager.class), items);
    }

    private ItemContainer container(Item... items)
    {
        ItemContainer container = mock(ItemContainer.class);
        when(container.getItems()).thenReturn(items);
        return container;
    }

    private void runLater()
    {
        List<Runnable> callbacks = new ArrayList<>(later);
        later.clear();
        callbacks.forEach(Runnable::run);
    }

    private void emptyHoldWidget(int slot)
    {
        Widget items = mock(Widget.class);
        Widget message = mock(Widget.class);
        when(client.getWidget(InterfaceID.SailingBoatCargohold.ITEMS)).thenReturn(items);
        when(items.getChild(0)).thenReturn(message);
        when(message.getText()).thenReturn("This cargo hold has no items to show here.");
        when(client.getVarbitValue(VarbitID.SAILING_LAST_PERSONAL_BOAT_BOARDED)).thenReturn(slot);
    }

    // A tagged cargo event updates the hold and refreshes the player inventory together.
    @Test
    void taggedCargoEventRefreshesBothContainers()
    {
        int hold = InventoryID.SAILING_BOAT_2_CARGOHOLD;
        ItemContainer inventory = container(new Item(REPAIR_KIT, 1));
        when(client.getItemContainer(InventoryID.INV)).thenReturn(inventory);
        eventPlugin.onItemContainerChanged(new ItemContainerChanged(hold | 0x8000, container(new Item(REPAIR_KIT, 2))));
        assertEquals(1, later.size());
        runLater();
        assertEquals(3, eventPlugin.countHeldEquivalent(REPAIR_KIT, "Repair kit"));
    }

    // Several events in one batch use the latest contents for each hold.
    @Test
    void latestCargoEventWinsBeforeRefresh()
    {
        int hold = InventoryID.SAILING_BOAT_1_CARGOHOLD;
        eventPlugin.onItemContainerChanged(new ItemContainerChanged(hold, container(new Item(REPAIR_KIT, 4))));
        eventPlugin.onItemContainerChanged(new ItemContainerChanged(hold, container(new Item(REPAIR_KIT, 1))));
        assertEquals(1, later.size());
        runLater();
        assertEquals(1, eventPlugin.countHeldEquivalent(REPAIR_KIT, "Repair kit"));
    }

    // An unavailable cargo container must preserve the last known count.
    @Test
    void nullCargoEventDoesNotClearCachedQuantity()
    {
        int hold = InventoryID.SAILING_BOAT_1_CARGOHOLD;
        eventPlugin.onItemContainerChanged(new ItemContainerChanged(hold, container(new Item(REPAIR_KIT, 2))));
        runLater();
        eventPlugin.onItemContainerChanged(new ItemContainerChanged(hold, null));
        runLater();
        assertEquals(2, eventPlugin.countHeldEquivalent(REPAIR_KIT, "Repair kit"));
    }

    // Loading an empty hold clears that boat after the interface is built, keeping other holdings.
    @Test
    void emptyWidgetClearsOnlySelectedHoldAtTickEnd()
    {
        ItemContainer bank = container(new Item(REPAIR_KIT, 3));
        ItemContainer inventory = container(new Item(REPAIR_KIT, 2));
        when(client.getItemContainer(InventoryID.BANK)).thenReturn(bank);
        when(client.getItemContainer(InventoryID.INV)).thenReturn(inventory);
        eventPlugin.refreshContainerCaches(java.util.Set.of(InventoryID.BANK, InventoryID.INV));
        eventPlugin.onItemContainerChanged(new ItemContainerChanged(InventoryID.SAILING_BOAT_1_CARGOHOLD, container(new Item(REPAIR_KIT, 4))));
        eventPlugin.onItemContainerChanged(new ItemContainerChanged(InventoryID.SAILING_BOAT_2_CARGOHOLD, container(new Item(REPAIR_KIT, 5))));
        runLater();
        ItemTask task = ItemTask.builder().itemId(REPAIR_KIT).itemName("Repair kit").quantity(100).build();
        eventPlugin.updateTaskInventoryCounts(task);
        assertEquals(14, task.getTotalInventoryQuantity());
        emptyHoldWidget(1);
        WidgetLoaded loaded = new WidgetLoaded();
        loaded.setGroupId(InterfaceID.SAILING_BOAT_CARGOHOLD);
        eventPlugin.onWidgetLoaded(loaded);
        assertEquals(14, eventPlugin.countHeldEquivalent(REPAIR_KIT, "Repair kit"));
        assertEquals(1, tickEnd.size());
        tickEnd.remove(0).run();
        assertEquals(10, eventPlugin.countHeldEquivalent(REPAIR_KIT, "Repair kit"));
        eventPlugin.updateTaskInventoryCounts(task);
        assertEquals(0, task.getInventoryQuantity(InventoryID.SAILING_BOAT_1_CARGOHOLD));
        assertEquals(5, task.getInventoryQuantity(InventoryID.SAILING_BOAT_2_CARGOHOLD));
        assertEquals(3, task.getInventoryQuantity(InventoryID.BANK));
        assertEquals(2, task.getInventoryQuantity(InventoryID.INV));
        assertEquals(10, task.getTotalInventoryQuantity());
    }

    // Each personal boat slot maps to its own cargo container, and invalid slots are rejected.
    @Test
    void mapsAllBoatSlots()
    {
        int[] ids = {InventoryID.SAILING_BOAT_1_CARGOHOLD, InventoryID.SAILING_BOAT_2_CARGOHOLD,
                InventoryID.SAILING_BOAT_3_CARGOHOLD, InventoryID.SAILING_BOAT_4_CARGOHOLD,
                InventoryID.SAILING_BOAT_5_CARGOHOLD};
        for (int i = 0; i < ids.length; i++)
        {
            assertEquals(ids[i], GoalTrackerPlugin.cargoHoldForBoatSlot(i + 1));
        }
        assertEquals(-1, GoalTrackerPlugin.cargoHoldForBoatSlot(0));
        assertEquals(-1, GoalTrackerPlugin.cargoHoldForBoatSlot(6));
    }

    // Unrelated widgets and nonempty cargo interfaces leave the cached quantities alone.
    @Test
    void unrelatedAndNonemptyWidgetsPreserveCounts()
    {
        eventPlugin.onItemContainerChanged(new ItemContainerChanged(InventoryID.SAILING_BOAT_1_CARGOHOLD, container(new Item(REPAIR_KIT, 2))));
        runLater();
        WidgetLoaded unrelated = new WidgetLoaded();
        unrelated.setGroupId(InterfaceID.BANKMAIN);
        eventPlugin.onWidgetLoaded(unrelated);
        assertTrue(tickEnd.isEmpty());
        emptyHoldWidget(1);
        Widget items = client.getWidget(InterfaceID.SailingBoatCargohold.ITEMS);
        when(items.getChild(0).getText()).thenReturn("Repair kit");
        assertFalse(eventPlugin.refreshEmptyCargoHold());
        assertEquals(2, eventPlugin.countHeldEquivalent(REPAIR_KIT, "Repair kit"));
    }

    // Saved task quantities survive serialization and retain cargo counts until that hold is refreshed.
    @Test
    void savedCargoQuantitiesSurviveReload()
    {
        ItemTask task = ItemTask.builder().itemId(REPAIR_KIT).itemName("Repair kit").quantity(100).acquired(5).build();
        task.setInventoryQuantity(InventoryID.BANK, 3);
        task.setInventoryQuantity(InventoryID.SAILING_BOAT_1_CARGOHOLD, 2);
        Goal goal = Goal.builder().description("Cargo").build();
        goal.getTasks().add(task);
        GoalSerializer serializer = new GoalSerializer(RuneLiteAPI.GSON);
        ItemTask restored = (ItemTask) serializer.deserialize(serializer.serialize(List.of(goal))).get(0).getTasks().get(0);
        assertEquals(5, restored.getTotalInventoryQuantity());
        emptyHoldWidget(1);
        assertTrue(eventPlugin.refreshEmptyCargoHold());
        eventPlugin.updateTaskInventoryCounts(restored);
        assertEquals(3, restored.getTotalInventoryQuantity());
    }
}
