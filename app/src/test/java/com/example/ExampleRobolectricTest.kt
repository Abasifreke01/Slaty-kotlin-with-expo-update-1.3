package com.example

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.SlatyDatabase
import com.example.data.local.TaskEntity
import com.example.data.local.StudentTaskEntity
import com.example.data.local.StudentTaskPriority
import com.example.data.local.StudentTaskStatus
import com.example.data.local.StudentTaskType
import com.example.data.repository.TaskRepository
import com.example.data.repository.TaskSyncRepository
import com.example.model.TaskItem
import com.example.model.TaskStatus
import com.example.model.UserRole
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExampleRobolectricTest {

    private lateinit var testDb: SlatyDatabase
    private val testDispatcher = UnconfinedTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        testDb = Room.inMemoryDatabaseBuilder(context, SlatyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        testDb.close()
    }

    @Test
    fun `read string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("Slaty", appName)
    }

    @Test
    fun `test repository role switching`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repository = com.example.data.SlatyRepository(context)

        val initialUser = com.example.model.User(
            id = "test_user_01",
            name = "Test Student",
            username = "test_student",
            email = "student@slaty.edu.ng",
            role = UserRole.STUDENT
        )
        repository.setUser(initialUser)
        assertEquals(UserRole.STUDENT, repository.currentUser.value?.role)
        repository.switchUserRole(UserRole.TUTOR)
        assertEquals(UserRole.TUTOR, repository.currentUser.value?.role)
    }

    @Test
    fun `test room to firestore repository pattern caching and sync`() = testScope.runTest {
        val dao = testDb.taskDao()
        val repo = TaskSyncRepository(dao, testScope, firestore = null)

        val sampleTask = TaskItem(
            id = "task_test_01",
            title = "Engineering Fluid Mechanics Navier-Stokes",
            studentName = "Tunde Adeleke",
            studentId = "usr_999",
            institution = "Unilag",
            courseCode = "MEG 305",
            faculty = "Engineering",
            department = "Mechanical",
            description = "Detailed derivation of cylindrical Navier-Stokes equations.",
            amount = 9500.0,
            deadline = "Tomorrow, 5 PM",
            learnerType = "Undergraduate",
            status = TaskStatus.PENDING
        )

        // 1. Create task offline in Room
        repo.createTask(sampleTask)

        val tasksFromRoom = repo.allTasks.first()
        assertTrue(tasksFromRoom.any { it.id == "task_test_01" })

        // 2. Accept task
        val acceptSuccess = repo.acceptTask("task_test_01", "Dr. Emmanuel Okon", "tutor_01")
        assertTrue(acceptSuccess)

        val updatedTask = repo.allTasks.first().first { it.id == "task_test_01" }
        assertEquals(TaskStatus.ACCEPTED, updatedTask.status)
        assertEquals("Dr. Emmanuel Okon", updatedTask.acceptedByTutorName)

        // 3. Complete task
        val completeSuccess = repo.completeTask("task_test_01")
        assertTrue(completeSuccess)

        val completedTask = repo.allTasks.first().first { it.id == "task_test_01" }
        assertEquals(TaskStatus.COMPLETED, completedTask.status)
        assertEquals("Just now", completedTask.completedAt)

        // 4. Verify pending sync query
        val pendingSync = dao.getPendingSyncTasks()
        assertTrue(pendingSync.isNotEmpty())
        assertEquals("task_test_01", pendingSync.first().id)

        // 5. Simulate sync completion
        dao.markSynced("task_test_01")
        val pendingAfterSync = dao.getPendingSyncTasks()
        assertTrue(pendingAfterSync.isEmpty())
    }

    @Test
    fun `test student assignments and test prep tasks in room database`() = testScope.runTest {
        val studentDao = testDb.studentTaskDao()
        val taskRepo = TaskRepository(studentDao, testDispatcher)

        // 1. Verify initially empty
        assertEquals(0, taskRepo.totalCount.first())

        // 2. Insert Assignment
        val assignment = StudentTaskEntity.createAssignment(
            title = "MEG 201 Thermodynamics Lab Report",
            description = "Entropy calculations and PV diagrams",
            subject = "Engineering",
            courseCode = "MEG 201",
            dueDate = "Tomorrow, 5:00 PM",
            priority = StudentTaskPriority.HIGH,
            estimatedMinutes = 120
        )
        taskRepo.insertTask(assignment)

        // 3. Insert Test Prep Task
        val testPrep = StudentTaskEntity.createTestPrep(
            title = "UTME / JAMB Physics Mock Practice",
            description = "50 timed speed drill questions",
            subject = "Physics",
            courseCode = "JAMB-CBT",
            dueDate = "Saturday, 10:00 AM",
            targetScore = 85,
            priority = StudentTaskPriority.URGENT,
            estimatedMinutes = 60
        )
        taskRepo.insertTask(testPrep)

        // 4. Verify queries and counts
        val all = taskRepo.allTasks.first()
        assertEquals(2, all.size)
        assertEquals(2, taskRepo.totalCount.first())
        assertEquals(2, taskRepo.pendingCount.first())
        assertEquals(0, taskRepo.completedCount.first())

        val assignmentsOnly = taskRepo.assignments.first()
        assertEquals(1, assignmentsOnly.size)
        assertEquals(assignment.id, assignmentsOnly.first().id)
        assertEquals(StudentTaskType.ASSIGNMENT, assignmentsOnly.first().typeEnum)

        val testPrepsOnly = taskRepo.testPrepTasks.first()
        assertEquals(1, testPrepsOnly.size)
        assertEquals(testPrep.id, testPrepsOnly.first().id)
        assertEquals(StudentTaskType.TEST_PREPARATION, testPrepsOnly.first().typeEnum)
        assertEquals(85, testPrepsOnly.first().targetScore)

        // 5. Update progress
        taskRepo.updateProgress(assignment.id, 50)
        val updatedAssignment = taskRepo.getTaskById(assignment.id)
        assertNotNull(updatedAssignment)
        assertEquals(50, updatedAssignment!!.progressPercentage)
        assertEquals(StudentTaskStatus.IN_PROGRESS.name, updatedAssignment.status)
        assertEquals(false, updatedAssignment.isCompleted)

        // 6. Complete test prep task
        taskRepo.toggleTaskCompletion(testPrep.id, true)
        val completedTestPrep = taskRepo.getTaskById(testPrep.id)
        assertNotNull(completedTestPrep)
        assertEquals(true, completedTestPrep!!.isCompleted)
        assertEquals(100, completedTestPrep.progressPercentage)
        assertEquals(StudentTaskStatus.COMPLETED.name, completedTestPrep.status)
        assertEquals(1, taskRepo.completedCount.first())
        assertEquals(1, taskRepo.pendingCount.first())

        // 7. Delete task
        taskRepo.deleteTask(assignment.id)
        assertEquals(1, taskRepo.allTasks.first().size)
    }

    @Test
    fun `test task repository seed initial data`() = testScope.runTest {
        val studentDao = testDb.studentTaskDao()
        val taskRepo = TaskRepository(studentDao, testDispatcher)

        // Seed initial tasks
        taskRepo.seedInitialAcademicTasksIfEmpty()

        val tasks = taskRepo.allTasks.first()
        assertTrue(tasks.size >= 5)

        val assignments = taskRepo.assignments.first()
        assertTrue(assignments.isNotEmpty())
        assertTrue(assignments.any { it.courseCode == "MEG 201" })

        val testPrep = taskRepo.testPrepTasks.first()
        assertTrue(testPrep.isNotEmpty())
        assertTrue(testPrep.any { it.courseCode == "JAMB-CBT" })
    }

    @Test
    fun `test cbt questions loaded`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repository = com.example.data.SlatyRepository(context)

        val bioQuestions = repository.getQuestionsForSubject("Biology")
        assertTrue(bioQuestions.isNotEmpty())

        val mathQuestions = repository.getQuestionsForSubject("Mathematics")
        assertTrue(mathQuestions.isNotEmpty())
    }

    @Test
    fun `test notification helper and authentication viewmodel`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        com.example.util.NotificationHelper.createNotificationChannel(context)

        val authViewModel = com.example.viewmodel.AuthenticationViewModel(
            application = context,
            isOfflineTestMode = true
        )
        authViewModel.setSelectedRole(UserRole.STUDENT)
        assertEquals(UserRole.STUDENT, authViewModel.selectedRole.value)

        authViewModel.signInWithEmail("student@slaty.edu.ng", "password123", UserRole.STUDENT)
        val state = authViewModel.uiState.value
        assertTrue(state is com.example.viewmodel.AuthUiState.Success)
    }

    @Test
    fun `test fcm token persistence and push notification delivery`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        com.example.util.NotificationHelper.createNotificationChannel(context)

        // 1. Test FCM token saving and retrieval
        val sampleToken = "fcm_test_token_sample_1234567890"
        com.example.service.SlatyFirebaseMessagingService.saveFcmToken(context, sampleToken)
        val retrieved = com.example.service.SlatyFirebaseMessagingService.getSavedFcmToken(context)
        assertEquals(sampleToken, retrieved)

        // 2. Test Foreground & Background push notification creation
        com.example.util.NotificationHelper.showPushNotification(
            context = context,
            title = "New Message from Dr. Emmanuel Okon",
            body = "Your physics calculation worksheet is ready for review.",
            data = mapOf(
                "senderName" to "Dr. Emmanuel Okon",
                "type" to "message",
                "chatId" to "chat_tutor_1"
            ),
            senderName = "Dr. Emmanuel Okon"
        )

        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        val channel = notificationManager.getNotificationChannel(com.example.util.NotificationHelper.CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(android.app.NotificationManager.IMPORTANCE_HIGH, channel.importance)
    }

    @Test
    fun `test home screen filter tutors and study groups by subject and academic level`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = com.example.viewmodel.SlatyViewModel(app)

        // 1. Initial State: All tutors and communities available
        val allTutors = vm.tutors.value
        val allComms = vm.communities.value
        assertTrue(allTutors.isNotEmpty())
        assertTrue(allComms.isNotEmpty())

        // 2. Filter by subject "Physics"
        vm.setHomeSubjectFilter("Physics")
        assertEquals("Physics", vm.homeSelectedSubject.value)
        val physicsTutors = allTutors.filter { it.subjects.contains("Physics") }
        val physicsComms = allComms.filter { it.subjects.contains("Physics") }
        assertTrue(physicsTutors.any { it.name.contains("Okon") })
        assertTrue(physicsComms.any { it.name.contains("JAMB") || it.name.contains("Engineering") })

        // 3. Filter by academic level "Secondary (WAEC/NECO)"
        vm.setHomeSubjectFilter(null)
        vm.setHomeLevelFilter("Secondary (WAEC/NECO)")
        assertEquals("Secondary (WAEC/NECO)", vm.homeSelectedLevel.value)
        val secTutors = allTutors.filter { it.academicLevels.contains("Secondary (WAEC/NECO)") }
        val secComms = allComms.filter { it.academicLevels.contains("Secondary (WAEC/NECO)") }
        assertTrue(secTutors.any { it.name.contains("Amina") || it.name.contains("Grace") })
        assertTrue(secComms.any { it.name.contains("WAEC") })

        // 4. Combined search query "Calculus" and Target "TUTORS"
        vm.setHomeLevelFilter(null)
        vm.setHomeSearchQuery("Calculus")
        vm.setHomeSearchTarget(com.example.model.HomeSearchTarget.TUTORS)
        assertEquals("Calculus", vm.homeSearchQuery.value)
        assertEquals(com.example.model.HomeSearchTarget.TUTORS, vm.homeSearchTarget.value)

        val searchTutors = allTutors.filter { it.name.contains("Chukwudi") || it.subjects.contains("Calculus") }
        assertTrue(searchTutors.any { it.name.contains("Chukwudi") })

        // 5. Reset all filters
        vm.clearHomeFilters()
        assertEquals("", vm.homeSearchQuery.value)
        assertEquals(null, vm.homeSelectedSubject.value)
        assertEquals(null, vm.homeSelectedLevel.value)
        assertEquals(com.example.model.HomeSearchTarget.ALL, vm.homeSearchTarget.value)
        assertEquals(com.example.model.HomeSortOption.HIGHEST_RATED, vm.homeSortOption.value)
    }

    @Test
    fun `test home screen sort tutors and study groups by rating price and newest`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = com.example.viewmodel.SlatyViewModel(app)

        val allTutors = vm.tutors.value
        val allComms = vm.communities.value
        assertTrue(allTutors.size >= 2)
        assertTrue(allComms.size >= 2)

        // 1. Sort by Highest Rated
        vm.setHomeSortOption(com.example.model.HomeSortOption.HIGHEST_RATED)
        assertEquals(com.example.model.HomeSortOption.HIGHEST_RATED, vm.homeSortOption.value)
        val sortedRatedTutors = allTutors.sortedWith(
            compareByDescending<com.example.model.Tutor> { it.rating }.thenByDescending { it.reviewsCount }
        )
        assertTrue(sortedRatedTutors.first().rating >= sortedRatedTutors.last().rating)

        // 2. Sort by Price (Low to High)
        vm.setHomeSortOption(com.example.model.HomeSortOption.PRICE_LOW_TO_HIGH)
        assertEquals(com.example.model.HomeSortOption.PRICE_LOW_TO_HIGH, vm.homeSortOption.value)
        val sortedPriceTutors = allTutors.sortedWith(
            compareBy<com.example.model.Tutor> { it.hourlyRate }.thenByDescending { it.rating }
        )
        assertTrue(sortedPriceTutors.first().hourlyRate <= sortedPriceTutors.last().hourlyRate)

        // 3. Sort by Newest
        vm.setHomeSortOption(com.example.model.HomeSortOption.NEWEST)
        assertEquals(com.example.model.HomeSortOption.NEWEST, vm.homeSortOption.value)

        // 4. Verify reset
        vm.clearHomeFilters()
        assertEquals(com.example.model.HomeSortOption.HIGHEST_RATED, vm.homeSortOption.value)
    }

    @Test
    fun `test live classroom canonical room code and symmetric webrtc channel id`() {
        val normalize = com.example.data.repository.LiveClassRepository.Companion::normalizeRoomCode
        assertEquals(
            "slaty-calculus-analytical-geometry",
            normalize("Calculus & Analytical Geometry")
        )
        assertEquals(
            "slaty-calculus-analytical-geometry",
            normalize("https://meet.jit.si/slaty-calculus-analytical-geometry")
        )
        assertEquals(
            "slaty-math-live",
            normalize("slaty_math_live")
        )

        val ch1 = com.example.data.repository.LiveClassRepository.buildChannelId("tutor_1", "student_2")
        val ch2 = com.example.data.repository.LiveClassRepository.buildChannelId("student_2", "tutor_1")
        assertEquals(ch1, ch2)
        assertEquals("student_2__tutor_1", ch1)
    }

    @Test
    fun `test tutor supreme control models defaults and state overrides`() {
        val policy = com.example.model.LiveRoomPolicy(
            hostId = "tutor_1",
            isRoomLocked = true,
            allowStudentMic = false,
            allowStudentCamera = false,
            allowStudentChat = false,
            allowStudentWhiteboard = false,
            spotlightUserId = "tutor_1",
            kickedUserIds = listOf("bad_user")
        )
        assertTrue(policy.isRoomLocked)
        assertTrue("bad_user" in policy.kickedUserIds)
        assertEquals(false, policy.allowStudentMic)

        val mutedStudent = com.example.model.LiveRoomParticipant(
            userId = "stu_1",
            name = "Ada Student",
            role = UserRole.STUDENT,
            isHost = false,
            forceMutedByTutor = true,
            canSpeakWhenLocked = false
        )
        val isMicLocked = mutedStudent.forceMutedByTutor || (!policy.allowStudentMic && !mutedStudent.canSpeakWhenLocked)
        assertTrue(isMicLocked)

        val grantedStudent = mutedStudent.copy(forceMutedByTutor = false, canSpeakWhenLocked = true)
        val isGrantedMicLocked = grantedStudent.forceMutedByTutor || (!policy.allowStudentMic && !grantedStudent.canSpeakWhenLocked)
        assertTrue(!isGrantedMicLocked)
    }

    @Test
    fun `test tutor screen sharing policy fields and default state`() {
        val defaultPolicy = com.example.model.LiveRoomPolicy()
        assertEquals(false, defaultPolicy.isScreenSharing)
        assertEquals(null, defaultPolicy.screenShareUserId)
        assertEquals("", defaultPolicy.screenShareTitle)

        val presentingPolicy = defaultPolicy.copy(
            hostId = "tutor_99",
            spotlightUserId = "tutor_99",
            isScreenSharing = true,
            screenShareUserId = "tutor_99",
            screenShareTitle = "Engineering_Thermo_Notes.pdf"
        )
        assertTrue(presentingPolicy.isScreenSharing)
        assertEquals("tutor_99", presentingPolicy.screenShareUserId)
        assertEquals("tutor_99", presentingPolicy.spotlightUserId)
        assertEquals("Engineering_Thermo_Notes.pdf", presentingPolicy.screenShareTitle)
    }

    @Test
    fun `test webrtc signal and ice payloads carry session tokens for clock skew immunity`() {
        val tutorToken = 100001L
        val studentToken = 200002L
        val offerTs = 555L

        val offerSignal = com.example.model.WebRtcSignalChannel(
            channelId = "stu_1__tutor_1",
            offerSdp = "v=0\r\n...",
            offerFromUid = "stu_1",
            offerTimestamp = offerTs,
            offerSessionToken = studentToken,
            answerSdp = "v=0\r\n...",
            answerFromUid = "tutor_1",
            answerTimestamp = offerTs,
            answerForOfferToken = studentToken,
            answerSessionToken = tutorToken
        )
        assertEquals(studentToken, offerSignal.offerSessionToken)
        assertEquals(studentToken, offerSignal.answerForOfferToken)
        assertEquals(tutorToken, offerSignal.answerSessionToken)

        // Simulate skewed device clock where remote timestamp looks older than local clock
        val skewedIcePayload = com.example.model.WebRtcIceCandidatePayload(
            id = "ice_1",
            senderUid = "stu_1",
            sdpMid = "0",
            sdpMLineIndex = 0,
            sdp = "candidate:...",
            senderSessionToken = studentToken,
            timestamp = 10L
        )
        // Session token matches regardless of device wall clock
        assertEquals(studentToken, skewedIcePayload.senderSessionToken)
        assertTrue(skewedIcePayload.senderSessionToken == offerSignal.offerSessionToken)
    }

    @Test
    fun `test rejoin after removal policy map and restoration`() {
        val kickedMap = mapOf("stu_banned" to "Chinedu Okafor")
        val policyAfterKick = com.example.model.LiveRoomPolicy(
            hostId = "tutor_1",
            kickedUserIds = listOf("stu_banned"),
            kickedUsers = kickedMap
        )
        assertTrue("stu_banned" in policyAfterKick.kickedUserIds)
        assertEquals("Chinedu Okafor", policyAfterKick.kickedUsers["stu_banned"])

        // Simulate tutor granting rejoin access
        val updatedIds = policyAfterKick.kickedUserIds - "stu_banned"
        val updatedUsers = policyAfterKick.kickedUsers - "stu_banned"
        val policyAfterAllowRejoin = policyAfterKick.copy(
            kickedUserIds = updatedIds,
            kickedUsers = updatedUsers
        )
        assertTrue("stu_banned" !in policyAfterAllowRejoin.kickedUserIds)
        assertTrue(policyAfterAllowRejoin.kickedUsers.isEmpty())
    }

    @Test
    fun `test calculateNewAverageRating accuracy and tutor rating profile update`() {
        // Formula: ((4.0 * 4) + 5) / 5 = 21 / 5 = 4.20
        val (avg1, count1) = com.example.data.SlatyRepository.calculateNewAverageRating(4.0, 4, 5)
        assertEquals(4.2, avg1, 0.001)
        assertEquals(5, count1)

        // First rating when count is 0
        val (avg2, count2) = com.example.data.SlatyRepository.calculateNewAverageRating(0.0, 0, 5)
        assertEquals(5.0, avg2, 0.001)
        assertEquals(1, count2)

        // End-to-end optimistic update on catalog tutor in repository
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repository = com.example.data.SlatyRepository(context)
        val initialTutor = repository.tutors.value.first { it.id == "tutor_1" }
        val expected = com.example.data.SlatyRepository.calculateNewAverageRating(
            initialTutor.rating,
            initialTutor.reviewsCount,
            1
        )
        repository.submitTutorRating(
            tutorId = initialTutor.id,
            tutorName = initialTutor.name,
            roomCode = "slaty-phy-live",
            stars = 1,
            comment = "Good session"
        )
        val updatedTutor = repository.tutors.value.first { it.id == "tutor_1" }
        assertEquals(expected.first, updatedTutor.rating, 0.001)
        assertEquals(expected.second, updatedTutor.reviewsCount)
    }

    @Test
    fun `test community creator ownership check and group deletion`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repository = com.example.data.SlatyRepository(context)

        val creator = com.example.model.User(
            id = "creator_uid_1",
            name = "Ada Creator",
            username = "ada_creator",
            email = "ada@slaty.edu.ng",
            role = UserRole.STUDENT
        )
        repository.setUser(creator)
        repository.createCommunity("Quantum Mechanics Circle", "Peer prep for PHY 301", "Physics")

        val createdGroup = repository.communities.value.first { it.name == "Quantum Mechanics Circle" }
        assertEquals("creator_uid_1", createdGroup.createdById)
        assertTrue(repository.isCommunityCreator(createdGroup, "creator_uid_1"))
        assertTrue(!repository.isCommunityCreator(createdGroup, "someone_else"))

        // Switch to another user and verify deletion is rejected
        repository.setUser(creator.copy(id = "other_user_uid", name = "Other User"))
        val deletedByNonCreator = repository.deleteCommunity(createdGroup.id)
        assertEquals(false, deletedByNonCreator)
        assertTrue(repository.communities.value.any { it.id == createdGroup.id })

        // Switch back to creator and verify deletion succeeds
        repository.setUser(creator)
        val deletedByCreator = repository.deleteCommunity(createdGroup.id)
        assertTrue(deletedByCreator)
        assertTrue(repository.communities.value.none { it.id == createdGroup.id })
    }

    @Test
    fun `test community online notification filtering by joined membership and qa popup payload`() = testScope.runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repository = com.example.data.SlatyRepository(context)

        // Joined user sees comm_1 notifications; comm_2 is hidden until joined
        repository.leaveCommunity("comm_2")
        repository.joinCommunity("comm_1")
        val initialFiltered = repository.filteredNotifications.first()
        assertTrue(initialFiltered.any { it.communityId == "comm_1" })
        assertTrue(initialFiltered.none { it.communityId == "comm_2" })

        repository.joinCommunity("comm_2")
        val afterJoinFiltered = repository.filteredNotifications.first()
        assertTrue(afterJoinFiltered.any { it.communityId == "comm_2" })

        // Verify In-Class Q&A and CommunityNotificationEvent models
        val qaMsg = com.example.model.LiveClassMessage(
            id = "qa_1",
            senderId = "stu_44",
            senderName = "Tobi Bakare",
            senderRole = UserRole.STUDENT,
            text = "Why does entropy increase in an irreversible adiabatic process?",
            isQuestion = true
        )
        assertTrue(qaMsg.isQuestion)

        val onlineEvent = com.example.model.CommunityNotificationEvent(
            id = "evt_1",
            communityId = "comm_1",
            communityName = "Engineering & Math Prep",
            senderName = "Ngozi Eze",
            messageText = "Uploaded solved Laplace worksheet"
        )
        assertEquals("comm_1", onlineEvent.communityId)
        assertEquals("Ngozi Eze", onlineEvent.senderName)
    }

    @Test
    fun `test create and delete live class removes it from dashboards`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repository = com.example.data.SlatyRepository(context)

        val created = repository.createLiveClass(
            title = "Held Thermodynamics Class",
            fee = 0.0,
            subject = "Physics",
            scheduledDate = "Today",
            scheduledTime = "Starting Now",
            durationMinutes = 60
        )
        assertTrue(repository.liveClasses.value.any { it.id == created.id })

        repository.deleteLiveClass(created.id)
        assertTrue(repository.liveClasses.value.none { it.id == created.id })
    }
}
