package io.milton.http.webdav;

import io.milton.event.EventManagerImpl;
import io.milton.http.Auth;
import io.milton.http.AuthenticationService;
import io.milton.http.ExistingEntityHandler;
import io.milton.http.HandlerHelper;
import io.milton.http.HttpExtension;
import io.milton.http.HttpManager;
import io.milton.http.ProtocolHandlers;
import io.milton.http.Request;
import io.milton.http.Request.Method;
import io.milton.http.Response;
import io.milton.http.ResourceFactory;
import io.milton.http.exceptions.BadRequestException;
import io.milton.http.exceptions.NotAuthorizedException;
import io.milton.http.json.CopyJsonResource;
import io.milton.http.json.MoveJsonResource;
import io.milton.http.json.PutJsonResource;
import io.milton.resource.CollectionResource;
import io.milton.resource.CopyableResource;
import io.milton.resource.DeletableResource;
import io.milton.resource.MoveableResource;
import io.milton.resource.PostableResource;
import io.milton.resource.PutableResource;
import io.milton.resource.Resource;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import junit.framework.TestCase;

/**
 * Permission checks on the source, the destination folder and an existing destination item, for the MOVE and COPY
 * methods and their _DAV equivalents, and on an existing item that a _DAV upload replaces
 */
public class MoveCopyPermissionsTest extends TestCase {

	private static final Auth AUTH = new Auth("user", new Object());

	private Folder src;
	private Folder dest;
	private Item item;
	private String responded;
	private Boolean overwrite;

	@Override
	protected void setUp() {
		src = new Folder("src");
		dest = new Folder("dest");
		item = src.add(new Item("a.txt"));
		overwrite = Boolean.TRUE;
	}

	@Override
	protected void tearDown() throws Exception {
		currentRequest().remove();
	}

	public void testOverwriteRefusedWithoutAnyPermission() throws Exception {
		for (Method m : methods()) {
			for (Item existing : existingItems()) {
				dest.denied.addAll(EnumSet.of(Method.MOVE, Method.COPY));
				existing.denied.add(Method.DELETE);
				assertRefused(m, existing);
			}
		}
	}

	public void testOverwriteRefusedWithoutDeleteOnExisting() throws Exception {
		for (Method m : methods()) {
			for (Item existing : existingItems()) {
				existing.denied.add(Method.DELETE);
				assertRefused(m, existing);
			}
		}
	}

	public void testOverwriteRefusedWithoutWriteOnFolder() throws Exception {
		for (Method m : methods()) {
			for (Item existing : existingItems()) {
				dest.denied.addAll(EnumSet.of(Method.MOVE, Method.COPY));
				assertRefused(m, existing);
			}
		}
	}

	public void testNewItemRefusedWithoutWriteOnFolder() throws Exception {
		dest.denied.addAll(EnumSet.of(Method.MOVE, Method.COPY));
		for (Method m : methods()) {
			run(m);
			assertEquals("respondUnauthorised", responded);
			assertNull(dest.child("a.txt"));
			assertSame(item, src.child("a.txt"));
		}
	}

	public void testOverwritePermitted() throws Exception {
		for (Method m : methods()) {
			for (Item existing : existingItems()) {
				run(m);
				assertEquals(m.code, "respondNoContent", responded);
				assertTrue(m.code, existing.deleted);
				assertNotNull(m.code, dest.child("a.txt"));
				assertEquals(m.code, m == Method.COPY, src.child("a.txt") != null);
			}
		}
	}

	public void testNewItemPermitted() throws Exception {
		for (Method m : methods()) {
			setUp();
			run(m);
			assertEquals(m.code, "respondCreated", responded);
			assertNotNull(m.code, dest.child("a.txt"));
			assertEquals(m.code, m == Method.COPY, src.child("a.txt") != null);
		}
	}

	public void testExistingKeptWhenOverwriteNotRequested() throws Exception {
		for (Method m : methods()) {
			for (Item existing : existingItems()) {
				overwrite = Boolean.FALSE;
				run(m);
				assertEquals(m.code, "respondPreconditionFailed", responded);
				assertKept(m, existing);
			}
		}
	}

	public void testDavRefusedWithoutWriteOnFolder() throws Exception {
		dest.denied.addAll(EnumSet.of(Method.MOVE, Method.COPY));
		for (Method m : methods()) {
			try {
				post(m, "/dest/a.txt");
				fail(m.code + " should be refused");
			} catch (NotAuthorizedException expected) {
				assertNull(m.code, dest.child("a.txt"));
				assertSame(m.code, item, src.child("a.txt"));
			}
		}
	}

	public void testDavPermitted() throws Exception {
		for (Method m : methods()) {
			setUp();
			post(m, "/dest/a.txt");
			assertNotNull(m.code, dest.child("a.txt"));
			assertEquals(m.code, m == Method.COPY, src.child("a.txt") != null);
		}
	}

	public void testDavRenameInSameFolderNeedsNoWriteOnFolder() throws Exception {
		src.denied.add(Method.MOVE);
		post(Method.MOVE, "/src/b.txt");
		assertNull(src.child("a.txt"));
		assertNotNull(src.child("b.txt"));
	}

	public void testDavSameFolderIsJudgedOnTheResolvedPath() throws Exception {
		dest.denied.add(Method.MOVE);
		for (String source : Arrays.asList("/dest/DavWWWRoot2", "/dest%2F/x/a.txt", "/src/dest/a.txt")) {
			try {
				post(Method.MOVE, source, "/dest/a.txt");
				fail(source + " should be refused");
			} catch (NotAuthorizedException expected) {
				assertNull(source, dest.child("a.txt"));
			}
		}
	}

	public void testDavCopyInSameFolderNeedsWriteOnFolder() throws Exception {
		src.denied.add(Method.COPY);
		try {
			post(Method.COPY, "/src/b.txt");
			fail("should be refused");
		} catch (NotAuthorizedException expected) {
			assertNull(src.child("b.txt"));
		}
	}

	public void testDavExistingItemKept() throws Exception {
		for (Method m : methods()) {
			for (Item existing : existingItems()) {
				try {
					post(m, "/dest/a.txt");
					fail(m.code + " should be refused");
				} catch (BadRequestException expected) {
					assertKept(m, existing);
				}
			}
		}
	}

	public void testDavUploadOverExistingRefusedWithoutDelete() throws Exception {
		for (Item existing : existingItems()) {
			existing.denied.add(Method.DELETE);
			upload();
			assertFalse(existing.deleted);
			assertSame(existing, dest.child("a.txt"));
		}
	}

	public void testDavUploadOverExistingPermitted() throws Exception {
		for (Item existing : existingItems()) {
			upload();
			assertTrue(existing.deleted);
			assertNotNull(dest.child("a.txt"));
		}
	}

	private void upload() throws Exception {
		currentRequest().set(request(Method.POST, "/dest/_DAV/PUT"));
		Map<String, String> params = new HashMap<>();
		params.put("name", "a.txt");
		params.put("content", "new");
		new PutJsonResource(dest, "/dest/_DAV/PUT", new EventManagerImpl()).processForm(params, Collections.emptyMap());
	}

	private static List<Method> methods() {
		return Arrays.asList(Method.MOVE, Method.COPY);
	}

	/**
	 * A file, then a folder, at the destination, each with fresh fixtures
	 */
	private Iterable<Item> existingItems() {
		final List<Item> kinds = Arrays.asList(new Item("a.txt"), new Folder("a.txt"));
		return () -> kinds.stream().map(existing -> {
			setUp();
			return dest.add(existing);
		}).iterator();
	}

	private void assertRefused(Method m, Item existing) throws Exception {
		run(m);
		assertEquals(m.code, "respondUnauthorised", responded);
		assertKept(m, existing);
	}

	private void assertKept(Method m, Item existing) {
		assertFalse(m.code, existing.deleted);
		assertSame(m.code, existing, dest.child("a.txt"));
		assertSame(m.code, item, src.child("a.txt"));
	}

	private void run(Method method) throws Exception {
		responded = null;
		WebDavResponseHandler responses = stub(WebDavResponseHandler.class, (proxy, m, args) -> {
			responded = m.getName();
			return null;
		});
		HandlerHelper helper = new HandlerHelper((AuthenticationService) null);
		UserAgentHelper agents = stub(UserAgentHelper.class, (proxy, m, args) -> false);
		ExistingEntityHandler handler = method == Method.MOVE
				? new MoveHandler(responses, helper, null, agents)
				: new CopyHandler(responses, helper, null, agents);
		HttpManager manager = new HttpManager(resources(), responses, new ProtocolHandlers(new ArrayList<HttpExtension>()), null, null, new EventManagerImpl(), null);
		handler.processExistingResource(manager, request(method, "/src/a.txt"), stub(Response.class, (proxy, m, args) -> null), item);
	}

	private void post(Method method, String destination) throws Exception {
		post(method, "/src/a.txt", destination);
	}

	private void post(Method method, String source, String destination) throws Exception {
		currentRequest().set(request(Method.POST, source + "/_DAV/" + method.code));
		PostableResource r = method == Method.MOVE
				? new MoveJsonResource("host", item, resources())
				: new CopyJsonResource("host", item, resources());
		r.processForm(Collections.singletonMap("destination", destination), null);
	}

	private Request request(Method method, String path) {
		final Map<String, Object> values = new HashMap<>();
		values.put("getMethod", method);
		values.put("getAuthorization", AUTH);
		values.put("getAbsolutePath", path);
		values.put("getDestinationHeader", "http://host/dest/a.txt");
		values.put("getOverwriteHeader", overwrite);
		return stub(Request.class, (proxy, m, args) -> values.get(m.getName()));
	}

	private ResourceFactory resources() {
		return (host, path) -> path.equals("/src") ? src : path.equals("/dest") ? dest : null;
	}

	@SuppressWarnings("unchecked")
	private static ThreadLocal<Request> currentRequest() throws Exception {
		Field f = HttpManager.class.getDeclaredField("tlRequest");
		f.setAccessible(true);
		return (ThreadLocal<Request>) f.get(null);
	}

	private static <T> T stub(Class<T> type, InvocationHandler handler) {
		return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
	}

	private static class Item implements MoveableResource, CopyableResource, DeletableResource {

		final Set<Method> denied = EnumSet.noneOf(Method.class);
		String name;
		Folder parent;
		boolean deleted;

		Item(String name) {
			this.name = name;
		}

		@Override
		public void moveTo(CollectionResource rDest, String newName) {
			parent.children.remove(this);
			name = newName;
			((Folder) rDest).add(this);
		}

		@Override
		public void copyTo(CollectionResource toCollection, String newName) {
			((Folder) toCollection).add(new Item(newName));
		}

		@Override
		public void delete() {
			deleted = true;
			parent.children.remove(this);
		}

		@Override
		public boolean authorise(Request request, Method method, Auth auth) {
			return auth == AUTH && !denied.contains(method);
		}

		@Override
		public String getName() {
			return name;
		}

		@Override
		public String getUniqueId() {
			return null;
		}

		@Override
		public Object authenticate(String user, String password) {
			return null;
		}

		@Override
		public String getRealm() {
			return null;
		}

		@Override
		public Date getModifiedDate() {
			return null;
		}

		@Override
		public String checkRedirect(Request request) {
			return null;
		}
	}

	private static class Folder extends Item implements PutableResource {

		final List<Item> children = new ArrayList<>();

		Folder(String name) {
			super(name);
		}

		<T extends Item> T add(T child) {
			child.parent = this;
			children.add(child);
			return child;
		}

		@Override
		public Resource child(String childName) {
			return children.stream().filter(c -> c.name.equals(childName)).findFirst().orElse(null);
		}

		@Override
		public Resource createNew(String newName, InputStream inputStream, Long length, String contentType) {
			return add(new Item(newName));
		}

		@Override
		public List<? extends Resource> getChildren() {
			return children;
		}
	}
}
